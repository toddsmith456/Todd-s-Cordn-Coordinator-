//! Real rmcp client and coordinator over the SDK's in-memory test relay.
//! This checks stream cancellation/cursor resume; it is not a network/device soak.
#![cfg(feature = "server")]

use contextvm_sdk::relay::mock::MockRelayPool;
use contextvm_sdk::transport::{
    client::{NostrClientTransport, NostrClientTransportConfig},
    open_stream::OpenStreamConfig,
    server::{NostrServerTransport, NostrServerTransportConfig},
};
use contextvm_sdk::{call_tool_stream, EncryptionMode, RelayPoolTrait};
use cordn_core::{Coordinator, CoordinatorOptions};
use cordn_server::{adapter::CoordinatorAdapter, config::ServerConfig, methods::CordnServer};
use futures::StreamExt;
use rmcp::{model::CallToolRequestParams, ClientHandler, ServiceExt};
use serde_json::{json, Value};
use std::{sync::Arc, time::Duration};

#[derive(Clone, Default)]
struct Client;
impl ClientHandler for Client {}

fn params(name: &'static str, value: Value) -> CallToolRequestParams {
    CallToolRequestParams::new(name).with_arguments(value.as_object().unwrap().clone())
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn client_can_abort_and_resume_group_stream_by_cursor() {
    let (client_pool, server_pool) = MockRelayPool::create_pair();
    let server_pubkey = server_pool.mock_public_key().to_hex();
    let coordinator = Coordinator::new(CoordinatorOptions {
        cleanup_interval_ms: Some(0),
        ..Default::default()
    });
    let adapter = Arc::new(CoordinatorAdapter::new(
        coordinator.clone(),
        ServerConfig::default().abuse_protection,
        cordn_core::default_now(),
    ));
    let transport = NostrServerTransport::with_relay_pool(
        NostrServerTransportConfig::default()
            .with_encryption_mode(EncryptionMode::Disabled)
            .with_open_stream(OpenStreamConfig::default().with_enabled(true)),
        Arc::new(server_pool) as Arc<dyn RelayPoolTrait>,
    )
    .await
    .unwrap();
    let shutdown = tokio_util::sync::CancellationToken::new();
    let server_shutdown = shutdown.clone();
    let server = tokio::spawn(async move {
        CordnServer::new(adapter)
            .serve_with_ct(transport, server_shutdown)
            .await
            .unwrap()
            .waiting()
            .await
    });
    tokio::time::sleep(Duration::from_millis(20)).await;
    let transport = NostrClientTransport::with_relay_pool(
        NostrClientTransportConfig::default()
            .with_server_pubkey(server_pubkey)
            .with_encryption_mode(EncryptionMode::Disabled)
            .with_relay_urls(vec!["wss://mock.relay".into()])
            .with_open_stream(OpenStreamConfig::default().with_enabled(true)),
        Arc::new(client_pool) as Arc<dyn RelayPoolTrait>,
    )
    .await
    .unwrap();
    let handle = transport.open_stream_handle();
    let client = tokio::time::timeout(Duration::from_secs(5), Client.serve(transport))
        .await
        .unwrap()
        .unwrap();
    let mut stream = call_tool_stream(
        client.peer(),
        &handle,
        params("msg_sub_many", json!({"groups":[{"gid":"test-group"}]})),
    )
    .await
    .unwrap();
    let posted = tokio::time::timeout(
        Duration::from_secs(5),
        client.peer().call_tool(params(
            "msg_post",
            json!({"gid":"test-group","msg_64":"b25l"}),
        )),
    )
    .await
    .unwrap()
    .unwrap();
    assert!(!posted.is_error.unwrap_or(false));
    let one: Value = serde_json::from_str(
        &tokio::time::timeout(Duration::from_secs(5), stream.stream.next())
            .await
            .unwrap()
            .unwrap()
            .unwrap(),
    )
    .unwrap();
    assert_eq!(one["msg_64"], "b25l");
    let cursor = one["cursor"].as_i64().unwrap();
    stream.abort(Some("test reconnect".into())).await;
    tokio::time::timeout(Duration::from_secs(5), async {
        while coordinator.get_active_subscription_count() != 0 {
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
    })
    .await
    .unwrap();
    let posted = client
        .peer()
        .call_tool(params(
            "msg_post",
            json!({"gid":"test-group","msg_64":"dHdv"}),
        ))
        .await
        .unwrap();
    assert!(!posted.is_error.unwrap_or(false));
    let mut resumed = call_tool_stream(
        client.peer(),
        &handle,
        params(
            "msg_sub_many",
            json!({"groups":[{"gid":"test-group","after":cursor}]}),
        ),
    )
    .await
    .unwrap();
    let two: Value = serde_json::from_str(
        &tokio::time::timeout(Duration::from_secs(5), resumed.stream.next())
            .await
            .unwrap()
            .unwrap()
            .unwrap(),
    )
    .unwrap();
    assert_eq!(two["msg_64"], "dHdv");
    assert!(two["cursor"].as_i64().unwrap() > cursor);
    // An orderly server shutdown must also release a still-active subscriber.
    shutdown.cancel();
    let _ = tokio::time::timeout(Duration::from_secs(5), server)
        .await
        .unwrap()
        .unwrap();
    tokio::time::timeout(Duration::from_secs(5), async {
        while coordinator.get_active_subscription_count() != 0 {
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
    })
    .await
    .unwrap();
    let _ = client.cancel().await;
    coordinator.close();
}
