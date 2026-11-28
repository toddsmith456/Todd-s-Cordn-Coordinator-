package org.cordn.coordinator.service

internal interface NativeCoordinator {
    fun runCoordinator(instanceId: String, configJson: String, privateKeyHex: String, dataDir: String, runtimeWorkers: Int): String?
    fun prepareStart(instanceId: String)
    fun stopCoordinator(instanceId: String)
    fun networkChanged(instanceId: String)
}

internal class CordnNative : NativeCoordinator {
    override external fun runCoordinator(instanceId: String, configJson: String, privateKeyHex: String, dataDir: String, runtimeWorkers: Int): String?
    override external fun prepareStart(instanceId: String)
    override external fun stopCoordinator(instanceId: String)
    override external fun networkChanged(instanceId: String)

    private companion object {
        init { System.loadLibrary("cordn_coordinator_app") }
    }
}
