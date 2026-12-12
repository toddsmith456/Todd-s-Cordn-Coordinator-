<script lang="ts">
	import { onMount, tick } from 'svelte';
	import QRCode from 'qrcode';
	import { openUrl } from '@tauri-apps/plugin-opener';
	import {
		defaultConfig,
		encodePubkey,
		listInstances,
		createInstance,
		deleteInstance,
		renameInstance,
		startInstance,
		stopInstance,
		getInstanceConfig,
		getInstanceDiagnostics,
		getInstanceStatus,
		flushDataInstance,
		resetIdentityInstance,
		publishRelayListInstance,
		restartScheduleInstance,
        saveReliability,
        type RecoveryMode,
		requestBatteryExemption,
		requestNotificationPermission,
		MAX_INSTANCES,
		type RestartSchedule,
		type PubkeyDisplay,
		type PublishRelayListResult,
		type ServiceDiagnostics,
		type ServiceStatus,
		type InstanceStatus
	} from '$lib/coordinator';
	import { DEFAULT_RELAY_POOL, pickRandomRelays, parseRelayInput } from '$lib/relayPool';

	let instances = $state<InstanceStatus[]>([]);
	let selectedId = $state<string>('');
	let newInstanceName = $state('');
	let renamingId = $state('');
	let renameValue = $state('');
	let instancesError = $state('');
	let status = $state<ServiceStatus>({ state: 'stopped', batteryExempt: false });
    let schedule = $state<RestartSchedule | null>(null);
    let scheduleEnabled = $state(false);
    let scheduleCount = $state('1');
    let firstRestart = $state('03:00');
    let secondRestart = $state('15:00');
    let scheduleBusy = $state(false);
    let scheduleError = $state('');
    let scheduleSaved = $state(false);
    let isAndroid = $state(false);
    let recoveryMode = $state<RecoveryMode>('balanced');
    let resumeAfterBoot = $state(false);
    let policyBusy = $state(false);
    let policyError = $state('');
    let policySaved = $state(false);

    function selectedInstance() { return instances.find((i) => i.instance.id === selectedId) ?? instances[0] ?? null; }

    async function refreshInstances(selectId?: string) {
        try {
            const res = await listInstances();
            instances = res.instances;
            const wanted = selectId ?? selectedId;
            if (wanted && instances.some((i) => i.instance.id === wanted)) selectedId = wanted;
            else selectedId = instances[0]?.instance.id ?? '';
            instancesError = '';
        } catch (cause) {
            instancesError = message(cause);
        }
    }

    async function loadSelectedInstance() {
        if (!selectedId) return;
        try {
            const [configResult, current] = await Promise.all([getInstanceConfig(selectedId), getInstanceStatus(selectedId)]);
            const saved = configResult.config;
            relays = (configResult.saved ? saved.relayUrls : pickRandomRelays(DEFAULT_RELAY_POOL, 3)).join('\n');
            serverName = saved.serverName;
            serverAbout = saved.serverAbout ?? '';
            serverWebsite = saved.serverWebsite ?? '';
            isAnnounced = saved.isAnnounced;
            maxAgeDays = saved.maxAgeDays;
            status = current;
            statusUnavailable = false;
            schedule = await restartScheduleInstance(selectedId);
            scheduleEnabled = schedule.enabled;
            scheduleCount = schedule.hourly ? 'hourly' : String(schedule.times.length);
            recoveryMode = schedule.recoveryMode ?? 'balanced';
            resumeAfterBoot = schedule.resumeAfterBoot ?? false;
            firstRestart = schedule.times[0] ?? '03:00';
            secondRestart = schedule.times[1] ?? '15:00';
            scheduleError = '';
            diagnostics = null;
            diagnosticsError = '';
            publishRelayResult = null;
            publishRelayError = '';
        } catch (cause) {
            error = message(cause);
        }
    }

    async function selectInstance(id: string) {
        if (id === selectedId) return;
        selectedId = id;
        error = '';
        await loadSelectedInstance();
    }

    async function createNewInstance() {
        try {
            instancesError = '';
            const info = await createInstance(newInstanceName.trim() || undefined);
            newInstanceName = '';
            await refreshInstances(info.id);
            await loadSelectedInstance();
        } catch (cause) { instancesError = message(cause); }
    }

    function startRename(id: string, name: string) { renamingId = id; renameValue = name; }
    async function saveRename() {
        if (!renamingId) return;
        try {
            await renameInstance(renamingId, renameValue.trim());
            renamingId = ''; renameValue = '';
            await refreshInstances(selectedId);
        } catch (cause) { instancesError = message(cause); }
    }
    async function removeInstance(id: string) {
        const inst = instances.find((i) => i.instance.id === id);
        if (!inst) return;
        if (!confirm(`Delete "${inst.instance.name}"? This removes its identity, config, and local data for that coordinator.`)) return;
        try {
            await deleteInstance(id);
            if (selectedId === id) selectedId = '';
            await refreshInstances();
            await loadSelectedInstance();
        } catch (cause) { instancesError = message(cause); }
    }

    async function refreshSchedule() {
        if (!selectedId) return;
        try { schedule = await restartScheduleInstance(selectedId); }
        catch (cause) { scheduleError = message(cause); }
    }

    async function saveSchedule(event: SubmitEvent) {
        event.preventDefault();
        if (!selectedId) return;
        scheduleBusy = true;
        scheduleError = '';
        scheduleSaved = false;
        try {
            schedule = await restartScheduleInstance(selectedId, 'save', scheduleEnabled,
                scheduleCount === '2' ? [firstRestart, secondRestart] : [firstRestart], scheduleCount === 'hourly');
            scheduleSaved = true;
        } catch (cause) { scheduleError = message(cause); }
        finally { scheduleBusy = false; }
    }

    async function savePolicy() {
        if (!selectedId) return;
        policyBusy = true; policyError = ''; policySaved = false;
        try { schedule = await saveReliability(selectedId, recoveryMode, resumeAfterBoot); policySaved = true; }
        catch (cause) { policyError = message(cause); }
        finally { policyBusy = false; }
    }

    async function allowAlarms() {
        if (!selectedId) return;
        try { await restartScheduleInstance(selectedId, 'permission'); }
        catch (cause) { scheduleError = message(cause); }
    }

	let diagnostics = $state<ServiceDiagnostics | null>(null);
	let diagnosticsOpen = $state(false);
	let diagnosticsError = $state('');
	let logView = $state<HTMLPreElement>();
	let relays = $state(defaultConfig.relayUrls.join('\n'));
	let relayBrowserOpen = $state(false);
	let relaySearch = $state('');
	let serverName = $state(defaultConfig.serverName);
	let serverAbout = $state('');
	let serverWebsite = $state('');
	let isAnnounced = $state(false);
	let maxAgeDays = $state(30);
	let privateKey = $state('');
	let busy = $state(false);
	let error = $state('');
	let pubkeyFormat = $state<'npub' | 'nprofile' | 'hex'>('npub');
	let pubkeyDisplay = $state<PubkeyDisplay | null>(null);
	let qrSvg = $state('');
	let dangerConfirm = $state<'' | 'flush' | 'reset'>(''); 
	let dangerTimer = 0;
	let statusUnavailable = $state(false);
	let publishRelayBusy = $state(false);
	let publishRelayResult = $state<PublishRelayListResult | null>(null);
	let publishRelayError = $state('');
    let healthLabel = $derived(statusUnavailable ? 'Status unavailable — check connection to service' : status.healthLabel ?? status.state);
	let active = $derived(['starting', 'running', 'stopping'].includes(status.state));
	const relaysList = $derived(parseRelayInput(relays));
	let relayCount = $derived(relaysList.length);
	const filteredRelayPool = $derived(
		DEFAULT_RELAY_POOL.filter((entry) => {
			const q = relaySearch.trim().toLowerCase();
			if (!q) return true;
			return (
				entry.url.toLowerCase().includes(q) ||
				entry.name.toLowerCase().includes(q) ||
				entry.note.toLowerCase().includes(q)
			);
		})
	);

	function addRelay(url: string) {
		const current = parseRelayInput(relays);
		if (current.includes(url)) return;
		relays = [...current, url].join('\n');
	}

	function removeRelay(url: string) {
		relays = parseRelayInput(relays)
			.filter((r) => r !== url)
			.join('\n');
	}

	function randomizeRelays() {
		const current = parseRelayInput(relays);
		if (current.length > 0 && !confirm('Replace the current relay list with 3 random relays from the vetted pool?')) {
			return;
		}
		relays = pickRandomRelays(DEFAULT_RELAY_POOL, 3).join('\n');
	}
	let pubkeyText = $derived(
		pubkeyFormat === 'hex' || !pubkeyDisplay
			? status.publicKey ?? ''
			: pubkeyFormat === 'npub'
				? pubkeyDisplay.npub
				: pubkeyDisplay.nprofile
	);
	let shareUrl = $derived(
		pubkeyDisplay ? `https://cordn.net/chat/coordinators?c=${pubkeyDisplay.nprofile}` : ''
	);

	onMount(() => {
        isAndroid = /Android/i.test(navigator.userAgent);
		void (async () => { await refreshInstances(); await loadSelectedInstance(); })();
		const poll = window.setInterval(() => { if (!document.hidden) void refresh(); }, 5_000);
        const focus = () => { void refreshSchedule(); };
        window.addEventListener('focus', focus);
        const visibility = () => { if (!document.hidden) { void refreshSchedule(); void refresh(); } };
        document.addEventListener('visibilitychange', visibility);
        return () => {
            window.clearInterval(poll);
            window.removeEventListener('focus', focus);
            document.removeEventListener('visibilitychange', visibility);
        };
	});

	async function load() {
		await refreshInstances();
		await loadSelectedInstance();
	}

    let refreshInFlight = false;
	async function refresh() {
        if (refreshInFlight) return;
        refreshInFlight = true;
		try {
			await refreshInstances(selectedId);
			if (selectedId) {
				status = await getInstanceStatus(selectedId);
				statusUnavailable = false;
			}
		} catch {
			statusUnavailable = true;
		}
		try { if (diagnosticsOpen) await refreshDiagnostics(); }
        finally { refreshInFlight = false; }
	}

	async function refreshDiagnostics() {
		if (!selectedId) return;
		const follow =
			!logView || logView.scrollHeight - logView.scrollTop - logView.clientHeight < 24;
		try {
			diagnostics = await getInstanceDiagnostics(selectedId);
			diagnosticsError = '';
			await tick();
			if (follow && logView) logView.scrollTop = logView.scrollHeight;
		} catch (cause) {
			diagnosticsError = message(cause);
		}
	}

    async function clearRecoveryLogs() {
        if (!selectedId) return;
        try { await restartScheduleInstance(selectedId, 'clearLogs'); await refreshDiagnostics(); }
        catch (cause) { diagnosticsError = message(cause); }
    }

	function toggleDiagnostics(event: Event) {
		diagnosticsOpen = (event.currentTarget as HTMLDetailsElement).open;
		if (diagnosticsOpen) void refreshDiagnostics();
	}

	$effect(() => {
		const key = status.publicKey;
		const relaysNow = relaysList.join('\n');
		if (!key) {
			pubkeyDisplay = null;
			return;
		}
		void encodePubkey(key, relaysNow ? relaysNow.split('\n') : []).then(
			(display) => (pubkeyDisplay = display),
			() => (pubkeyDisplay = null)
		);
	});

	$effect(() => {
		const url = shareUrl;
		if (!url) {
			qrSvg = '';
			return;
		}
		void QRCode.toString(url, { type: 'svg', margin: 0, errorCorrectionLevel: 'M' }).then(
			(svg) => (qrSvg = svg),
			() => (qrSvg = '')
		);
	});

	async function copy(text: string) {
		try {
			await navigator.clipboard.writeText(text);
		} catch (cause) {
			error = message(cause);
		}
	}

	async function shareLink() {
		try {
			await navigator.share({ title: "Todd's Coordinator", url: shareUrl });
		} catch (cause) {
			error = message(cause);
		}
	}

	async function openExternally() {
		try {
			await openUrl(shareUrl);
		} catch (cause) {
			error = message(cause);
		}
	}

	function armDanger(which: 'flush' | 'reset') {
		dangerConfirm = dangerConfirm === which ? '' : which;
		window.clearTimeout(dangerTimer);
		if (dangerConfirm) dangerTimer = window.setTimeout(() => (dangerConfirm = ''), 4_000);
	}

	async function runDestructive(action: 'flush' | 'reset') {
		if (!selectedId) return;
		dangerConfirm = '';
		busy = true;
		error = '';
		try {
			status = action === 'flush' ? await flushDataInstance(selectedId) : await resetIdentityInstance(selectedId);
			await refreshInstances(selectedId);
		} catch (cause) {
			error = message(cause);
		} finally {
			busy = false;
		}
	}

	async function startCoordinator(event: SubmitEvent) {
		event.preventDefault();
		if (!selectedId) return;
		busy = true;
		error = '';
		try {
			await requestNotificationPermission().catch(() => undefined);
			status = await startInstance(
				selectedId,
				{
					relayUrls: relays
						.split(/[\n,]/)
						.map((relay) => relay.trim())
						.filter(Boolean),
					serverName,
					serverAbout: serverAbout.trim() || null,
					serverWebsite: serverWebsite.trim() || null,
					isAnnounced,
					maxAgeDays
				},
				privateKey.trim() || undefined
			);
			privateKey = '';
			await refreshInstances(selectedId);
		} catch (cause) {
			error = message(cause);
		} finally {
			busy = false;
		}
	}

	async function stopCoordinator() {
		if (!selectedId) return;
		busy = true;
		error = '';
		try {
			status = await stopInstance(selectedId);
			await refreshInstances(selectedId);
		} catch (cause) {
			error = message(cause);
		} finally {
			busy = false;
		}
	}

	async function improveReliability() {
		try {
			await requestBatteryExemption();
		} catch (cause) {
			error = message(cause);
		}
	}

	async function doPublishRelayList() {
		if (!selectedId) return;
		publishRelayBusy = true;
		publishRelayError = '';
		publishRelayResult = null;
		try {
			publishRelayResult = await publishRelayListInstance(selectedId);
		} catch (cause) {
			publishRelayError = message(cause);
		} finally {
			publishRelayBusy = false;
		}
	}

	function formatBytes(bytes: number): string {
		if (bytes < 1024) return `${bytes} B`;
		if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
		return `${(bytes / 1024 / 1024).toFixed(1)} MB`;
	}

	function formatUptime(startedAt: number | null): string {
		if (!startedAt || status.state !== 'running') return '—';
		const seconds = Math.max(0, Math.floor((Date.now() - startedAt) / 1000));
		const days = Math.floor(seconds / 86_400);
		const hours = Math.floor((seconds % 86_400) / 3_600);
		const minutes = Math.floor((seconds % 3_600) / 60);
		if (days) return `${days}d ${hours}h`;
		if (hours) return `${hours}h ${minutes}m`;
		return `${minutes}m ${seconds % 60}s`;
	}

	function count(value: number | null): string {
		return value?.toLocaleString() ?? '—';
	}

	function message(cause: unknown): string {
		return cause instanceof Error ? cause.message : String(cause);
	}
</script>

<svelte:head>
	<title>Todd's Coordinator</title>
	<meta
		name="description"
		content="Run a private cordn MLS delivery coordinator from this Android device"
	/>
</svelte:head>

<main>
	<header>
		<div class="mark" aria-hidden="true"><span></span></div>
		<div>
			<p class="eyebrow">CORDN</p>
			<h1>Coordinator</h1>
		</div>
		<div class:running={status.state === 'running' && !statusUnavailable && (healthLabel.startsWith('Relay connected') || healthLabel.startsWith('Partially connected'))} class="status-dot" title={status.state}></div>
	</header>

	<details class="panel instances-panel">
		<summary>
			<span>
				<strong>Coordinators</strong>
				<small>{instances.find((item) => item.instance.id === selectedId)?.instance.name ?? 'Select a coordinator'} · {instances.length} / {MAX_INSTANCES}</small>
				{#if instancesError}<small class="instances-warning" role="alert">{instancesError}</small>{/if}
			</span>
		</summary>
		<div class="panel-content">
		<div class="instances-head">
			<div class="instances-add">
				<input type="text" placeholder="New coordinator name" bind:value={newInstanceName} maxlength="64" />
				<button type="button" class="small-btn" onclick={createNewInstance} disabled={instances.length >= MAX_INSTANCES}>Add</button>
			</div>
		</div>
		<div class="instances-list">
			{#each instances as inst (inst.instance.id)}
				<div class="instance-row" class:selected={inst.instance.id === selectedId}>
					<button type="button" class="instance-select" onclick={() => selectInstance(inst.instance.id)}>
						<span class="instance-dot" class:running={inst.status.state === 'running'} class:error={inst.status.state === 'error'}></span>
						<span class="instance-name">{inst.instance.name}</span>
						<span class="instance-state">{inst.status.state}</span>
					</button>
					<div class="instance-actions">
						{#if renamingId === inst.instance.id}
							<input class="rename-input" bind:value={renameValue} maxlength="64" />
							<button type="button" class="small-btn" onclick={saveRename}>Save</button>
							<button type="button" class="small-btn muted" onclick={() => (renamingId = '')}>Cancel</button>
						{:else}
							<button type="button" class="small-btn muted" onclick={() => startRename(inst.instance.id, inst.instance.name)}>Rename</button>
							<button type="button" class="small-btn danger-text" onclick={() => removeInstance(inst.instance.id)} disabled={instances.length <= 1 || ['starting','running','stopping'].includes(inst.status.state) || inst.status.wanted === true}>Delete</button>
						{/if}
					</div>
				</div>
			{/each}
		</div>
		<p class="status-copy">Each coordinator has its own identity, relays, and local data. You can run up to {MAX_INSTANCES} at once.</p>
		</div>
	</details>

	<section class="status-card" aria-live="polite">
		<div class="status-heading">
			<div>
				<p class="label">Status{#if selectedInstance()} · {selectedInstance()?.instance.name}{/if}</p>
				<strong>{healthLabel}</strong>
				<p class="status-copy">
					{status.state === 'running'
						? 'Local transport status only. Relay acknowledgement does not prove client receipt.'
						: status.state === 'starting'
							? 'Starting the background service…'
							: status.state === 'stopping'
								? 'Shutting down safely…'
								: 'Start when you are ready'}
				</p>
			</div>
		</div>

		{#if active || status.wanted}
			<button
				class="action stop"
				type="button"
				onclick={stopCoordinator}
				disabled={busy || status.state === 'stopping'}
			>
				{status.state === 'stopping'
					? 'Stopping…'
					: status.state === 'error'
						? 'Stop recovery'
						: 'Stop coordinator'}
			</button>
		{:else}
			<button class="action start" type="submit" form="configuration" disabled={busy}>
				{busy ? 'Starting…' : 'Start coordinator'}
			</button>
		{/if}

        {#if status.state === 'running' && status.health}
            <p class="status-copy">Relays: {status.health.connectedRelays}/{status.health.totalRelays} · Rejected subscriptions: {status.health.rejectedSubscriptions} · Retry attempts: {status.health.subscriptionRepairs}</p>
            <p class="status-copy">Last request: {status.health.lastRequestAt ? new Date(status.health.lastRequestAt).toLocaleString() : 'None observed'} · Last relay acknowledgement: {status.health.lastRelayAckAt ? new Date(status.health.lastRelayAckAt).toLocaleString() : 'None observed'}</p>
        {/if}
		{#if status.publicKey}
			<div class="identity">
				<div class="identity-head">
					<p class="label">Coordinator identity</p>
					<div class="format-switch" role="group" aria-label="Public key format">
						{#each ['npub', 'nprofile', 'hex'] as fmt}
							<button
								type="button"
								class:active={pubkeyFormat === fmt}
								onclick={() => (pubkeyFormat = fmt as (typeof pubkeyFormat))}
							>
								{fmt}
							</button>
						{/each}
					</div>
				</div>
				<button type="button" class="copy" onclick={() => copy(pubkeyText)}>
					<code>{pubkeyText}</code>
					<span>Copy</span>
				</button>
			</div>
		{/if}

		{#if !status.batteryExempt}
			<div class="reliability">
				<div>
					<strong>Background use restricted</strong>
					<p>Android may pause relay connections while sleeping.</p>
				</div>
				<button type="button" onclick={improveReliability}>Allow</button>
			</div>
		{/if}
	</section>

	{#if status.recoveryAttempt && status.recoveryAttempt > 0}
		<p class="recovery" role="status">
			Recovery attempt {status.recoveryAttempt}{#if status.nextRetryAt}
				— next retry {new Date(status.nextRetryAt).toLocaleTimeString()}{/if}{#if status.lastError}
				<br /><span class="recovery-error">Last error: {status.lastError}</span>{/if}
		</p>
	{:else if error || status.lastError}
		<p class="error" role="alert">{error || status.lastError}</p>
	{/if}

    {#if isAndroid}
    <details class="panel schedule-panel">
        <summary><span><strong>Automatic recovery</strong><small>{recoveryMode} · local checks only</small></span></summary>
        <div class="panel-content schedule-content">
            <label>Recovery mode
                <select bind:value={recoveryMode} onchange={() => (policySaved = false)} disabled={policyBusy}>
                    <option value="conservative">Conservative</option>
                    <option value="balanced">Balanced (recommended)</option>
                    <option value="aggressive">Aggressive</option>
                </select>
            </label>
            <p class="schedule-description">Conservative recovers from a confirmed failure or sustained stall. Balanced also restarts after prolonged relay loss and failed repair. Aggressive responds sooner to the same signs and may interrupt connections more often. Preventive schedules below are independently opt-in for any mode. A restart interrupts active connections.</p>
            <label class="toggle"><input type="checkbox" bind:checked={resumeAfterBoot} onchange={() => (policySaved = false)} disabled={policyBusy} />Resume this coordinator after reboot</label>
            <p class="schedule-description">Only coordinators left running are resumed, after unlock when Android allows. Force-stop and manual Stop are respected. Health checks are local; delivery is not verified.</p>
            <button type="button" class="action start" onclick={savePolicy} disabled={policyBusy || !selectedId}>{policyBusy ? 'Saving…' : 'Save recovery settings'}</button>
            {#if policySaved}<p role="status">Recovery settings saved.</p>{/if}
            {#if policyError}<p class="inline-error" role="alert">{policyError}</p>{/if}
        </div>
    </details>
    {/if}
    <details class="panel schedule-panel">
        <summary>
            <span>
                <strong>Scheduled restarts</strong>
                <small>{schedule?.enabled ? (schedule.hourly ? 'Every hour' : `${schedule.times.join(' & ')} · daily`) : 'Off · a fresh connection, on your schedule'}</small>
            </span>
        </summary>
        <form class="panel-content schedule-content" onsubmit={saveSchedule} oninput={() => (scheduleSaved = false)}>
            <label class="toggle"><input type="checkbox" bind:checked={scheduleEnabled} disabled={!schedule || scheduleBusy} />Enable scheduled restarts</label>
            <p class="schedule-description">Wake the phone to safely restart a running coordinator. A manual Stop is always respected. Your identity and data stay unchanged.</p>
            <fieldset class="schedule-fields" disabled={!scheduleEnabled || scheduleBusy || !schedule}>
                <div class="frequency" role="group" aria-label="Restarts per day">
                    <button type="button" class:selected={scheduleCount === '1'} aria-pressed={scheduleCount === '1'} onclick={() => { scheduleCount = '1'; scheduleSaved = false; }}>Once daily</button>
                    <button type="button" class:selected={scheduleCount === '2'} aria-pressed={scheduleCount === '2'} onclick={() => { scheduleCount = '2'; scheduleSaved = false; }}>Twice daily</button>
                    {#if isAndroid}<button type="button" class:selected={scheduleCount === 'hourly'} aria-pressed={scheduleCount === 'hourly'} onclick={() => { scheduleCount = 'hourly'; scheduleSaved = false; }}>Every hour</button>{/if}
                </div>
                {#if scheduleCount !== 'hourly'}<div class="row">
                    <label>First restart<input type="time" bind:value={firstRestart} required /></label>
                    {#if scheduleCount === '2'}<label>Second restart<input type="time" bind:value={secondRestart} required /></label>{/if}
                </div>
                <small>Phone’s local time · follows time-zone changes · keep times 15+ minutes apart</small>{:else}<small>At the start of each local hour, only while running. This interrupts active connections and may increase battery use.</small>{/if}
            </fieldset>
            {#if schedule && !schedule.exactAlarmAllowed}
                <div class="reliability alarm-permission">
                    <div><strong>Allow precise wakeups</strong><p>Enable Alarms &amp; reminders in Android, return here, then save.</p></div>
                    <button type="button" onclick={allowAlarms}>Allow</button>
                </div>
            {/if}
            <button class="action start" type="submit" disabled={scheduleBusy || !schedule || (scheduleEnabled && !schedule.exactAlarmAllowed)}>{scheduleBusy ? 'Saving…' : 'Save schedule'}</button>
            <p class="schedule-next" aria-live="polite">{scheduleSaved ? 'Saved. ' : ''}{schedule?.nextAlarm ? `Next wakeup: ${new Date(schedule.nextAlarm).toLocaleString([], { weekday: 'short', hour: 'numeric', minute: '2-digit' })} · only restarts if running` : 'No restart alarm scheduled.'}</p>
            {#if scheduleError}<p class="inline-error" role="alert">{scheduleError}</p>{/if}
            <small>Android force-stop disables alarms until you open the app again. Manufacturer battery restrictions can affect delivery.</small>
        </form>
    </details>

	<details class="panel share">
		<summary>
			<span>
				<strong>Connect &amp; share</strong>
				<small>QR code and coordinator link</small>
			</span>
		</summary>
		<div class="panel-content">
			{#if shareUrl}
				{#if qrSvg}
					<div class="qr" aria-label="QR code with the coordinator link">{@html qrSvg}</div>
				{/if}
				<button type="button" class="copy" onclick={() => copy(shareUrl)}>
					<code>{shareUrl}</code>
					<span>Copy</span>
				</button>
				<div class="share-actions">
					{#if 'share' in navigator}
						<button type="button" onclick={shareLink}>Share</button>
					{/if}
					<button type="button" onclick={openExternally}>Open</button>
				</div>
			{:else}
				<p class="loading">Start the coordinator once to create its identity.</p>
			{/if}
			{#if status.publicKey}
				<div class="publish-relay-section">
					<div>
						<strong>Publish relay list</strong>
						<small>Announce your coordinator's relays as a kind 10002 event so clients can discover and connect to it automatically.</small>
					</div>
					<button
						type="button"
						class="publish-relay-btn"
						onclick={doPublishRelayList}
						disabled={publishRelayBusy}
					>
						{publishRelayBusy ? 'Publishing…' : 'Publish'}
					</button>
				</div>
				{#if publishRelayResult}
					<p class="publish-relay-success">
						Published to {publishRelayResult.sent} relay{publishRelayResult.sent !== 1 ? 's' : ''}
						{#if publishRelayResult.failed > 0}
							({publishRelayResult.failed} failed)
						{/if}
					</p>
				{/if}
				{#if publishRelayError}
					<p class="inline-error" role="alert">{publishRelayError}</p>
				{/if}
			{/if}
		</div>
	</details>

	<details class="panel diagnostics" ontoggle={toggleDiagnostics}>
		<summary>
			<span>
				<strong>Activity & logs</strong>
				<small>{status.state === 'running' ? 'Live diagnostics' : 'Coordinator diagnostics'}</small>
			</span>
		</summary>
		<div class="panel-content">
			{#if diagnostics}
				<div class="stats">
					<div><span>Uptime</span><strong>{formatUptime(diagnostics.startedAt)}</strong></div>
					<div><span>Storage</span><strong>{formatBytes(diagnostics.storageBytes)}</strong></div>
					<div><span>Key packages</span><strong>{count(diagnostics.keyPackages)}</strong></div>
					<div><span>Welcomes</span><strong>{count(diagnostics.welcomes)}</strong></div>
					<div><span>Join requests</span><strong>{count(diagnostics.joinRequests)}</strong></div>
					<div><span>Messages</span><strong>{count(diagnostics.groupMessages)}</strong></div>
				</div>
				<div class="log-heading">
					<span>{isAndroid ? 'Local recovery events' : 'Service log'}</span>
                    {#if isAndroid}<button class="small-btn muted" type="button" onclick={clearRecoveryLogs}>Clear</button>{/if}
					<span class:live={status.state === 'running'} class="live-label">
						{status.state === 'running' ? 'Live' : 'Idle'}
					</span>
				</div>
				<pre bind:this={logView}>{diagnostics.logs.trimEnd() || 'No log entries yet.'}</pre>
			{:else if diagnosticsError}
				<p class="inline-error">{diagnosticsError}</p>
			{:else}
				<p class="loading">Loading diagnostics…</p>
			{/if}
		</div>
	</details>

	<form id="configuration" onsubmit={startCoordinator}>
		<details class="panel configuration">
			<summary>
				<span>
					<strong>Configuration</strong>
					<small>{relayCount} {relayCount === 1 ? 'relay' : 'relays'} · {maxAgeDays}-day retention</small>
				</span>
			</summary>
			<fieldset disabled={active || busy} aria-label="Coordinator configuration">
				<label>
					<span>Relay URLs</span>
					<textarea bind:value={relays} rows="4" required spellcheck="false"></textarea>
					<small>One wss:// URL per line. Fresh setups start with 3 random vetted relays.</small>
				</label>
				<div class="relay-actions">
					<button type="button" class="relay-action" onclick={randomizeRelays}>Pick 3 random</button>
					<button type="button" class="relay-action" onclick={() => (relayBrowserOpen = true)}>Browse relays</button>
				</div>
				{#if relayBrowserOpen}
					<div class="relay-browser" role="dialog" aria-label="Browse relays">
						<div class="relay-browser-header">
							<div>
								<strong>Browse relays</strong>
								<small>{DEFAULT_RELAY_POOL.length} vetted relays · add any you want</small>
							</div>
							<button type="button" class="relay-close" onclick={() => (relayBrowserOpen = false)}>Close</button>
						</div>
						<input
							class="relay-search"
							bind:value={relaySearch}
							type="search"
							placeholder="Search relays..."
							spellcheck="false"
						/>
						<div class="relay-list" role="list">
							{#each filteredRelayPool as entry (entry.url)}
								{@const added = relaysList.includes(entry.url)}
								<div class="relay-item" role="listitem">
									<div class="relay-item-info">
										<div class="relay-item-top">
											<strong>{entry.name}</strong>
											{#if entry.ephemeralAdvertised}
												<span class="relay-badge">NIP-16</span>
											{/if}
										</div>
										<code>{entry.url}</code>
										<small>{entry.note}</small>
									</div>
									<button
										type="button"
										class="relay-add"
										class:added
										onclick={() => (added ? removeRelay(entry.url) : addRelay(entry.url))}
									>
										{added ? 'Added' : 'Add'}
									</button>
								</div>
							{/each}
						</div>
					</div>
				{/if}

				<label>
					<span>Server name</span>
					<input bind:value={serverName} required maxlength="100" />
				</label>

				<label>
					<span>About <em>optional</em></span>
					<input bind:value={serverAbout} maxlength="280" />
				</label>

				<label>
					<span>Website <em>optional</em></span>
					<input bind:value={serverWebsite} inputmode="url" placeholder="https://" />
				</label>

				<div class="row">
					<label>
						<span>Welcome &amp; join-request retention (days)</span>
						<input bind:value={maxAgeDays} type="number" min="0" max="3650" required />
						<small>0 keeps these queues indefinitely. Group messages and key packages are not removed by this setting.</small>
					</label>
					<label class="toggle">
						<input bind:checked={isAnnounced} type="checkbox" />
						<span>Announce server</span>
					</label>
				</div>

				<details class="identity-import">
					<summary>Import an existing identity</summary>
					<label>
						<span>Private key</span>
						<input
							bind:value={privateKey}
							type="password"
							inputmode="text"
							minlength="64"
							maxlength="64"
							autocomplete="off"
							placeholder="Leave empty to generate securely"
						/>
					</label>
				</details>

				<div class="danger-zone">
					<strong>Danger zone</strong>
					<div class="danger-row">
						<div>
							<strong>Erase coordinator data</strong>
							<small
								>Deletes all stored key packages, welcomes and messages. Keeps the identity and
									configuration.</small
								>
						</div>
						<button
							type="button"
							class="danger"
							onclick={() =>
								dangerConfirm === 'flush' ? void runDestructive('flush') : armDanger('flush')}
						>
							{dangerConfirm === 'flush' ? 'Tap again to erase' : 'Erase'}
						</button>
					</div>
					<div class="danger-row">
						<div>
							<strong>Reset identity</strong>
							<small
								>Deletes the coordinator identity and all data. A new key is generated on next start —
									clients must use the new one.</small
								>
						</div>
						<button
							type="button"
							class="danger"
							onclick={() =>
								dangerConfirm === 'reset' ? void runDestructive('reset') : armDanger('reset')}
						>
							{dangerConfirm === 'reset' ? 'Tap again to reset' : 'Reset'}
						</button>
					</div>
				</div>
			</fieldset>
		</details>
	</form>
</main>

<style>
    .schedule-content { display: grid; gap: 12px; }
    .schedule-description, .schedule-next { color: #83a690; font-size: .75rem; line-height: 1.5; }
    .schedule-fields { padding: 0; gap: 12px; }
    .schedule-fields:disabled { opacity: .45; }
    .frequency { display: flex; gap: 6px; padding: 4px; border: 1px solid #2a3930; border-radius: 11px; background: #0a0e0c; }
    .frequency button { flex: 1; padding: 9px; background: transparent; color: #83a690; font-size: .78rem; font-weight: 700; }
    .frequency button.selected { background: #203e2c; color: #a3f0bd; }
    .schedule-content .action, .alarm-permission { margin-top: 0; }
    .schedule-content > small { font-size: .68rem; line-height: 1.5; }

	:global(*) { box-sizing: border-box; }
	:global(html) { color-scheme: dark; background: #090b0a; font-family: Inter, ui-sans-serif, system-ui, sans-serif; }
	:global(body) { margin: 0; min-width: 320px; background: radial-gradient(circle at 50% -20%, #193127 0, #090b0a 42%); color: #edf6f0; }
	:global(button), :global(input), :global(textarea) { font: inherit; }
	main { width: min(100%, 520px); min-height: 100vh; margin: auto; padding: max(28px, env(safe-area-inset-top)) 20px max(32px, env(safe-area-inset-bottom)); }
	header { display: flex; align-items: center; gap: 12px; margin-bottom: 24px; }
	h1, p { margin: 0; }
	h1 { font-size: 1.45rem; letter-spacing: -.03em; }
	.eyebrow, .label { color: #83a690; font-size: .72rem; font-weight: 700; letter-spacing: .12em; text-transform: uppercase; }
	.mark { position: relative; display: grid; width: 42px; height: 42px; place-items: center; border: 1px solid #355744; border-radius: 50%; }
	.mark::before, .mark span { content: ''; position: absolute; border: 2px solid #70e49b; border-radius: 50%; }
	.mark::before { width: 22px; height: 22px; }
	.mark span { width: 7px; height: 7px; background: #70e49b; }
	.status-dot { width: 9px; height: 9px; margin-left: auto; border-radius: 50%; background: #66706a; box-shadow: 0 0 0 5px #66706a18; }
	.status-dot.running { background: #70e49b; box-shadow: 0 0 0 5px #70e49b18, 0 0 16px #70e49b80; }
	.status-card, .panel, .instances-panel { margin-bottom: 12px; border: 1px solid #202b24; border-radius: 16px; background: #101512e6; }
	.instances-head { display: flex; justify-content: space-between; gap: 12px; align-items: end; flex-wrap: wrap; margin-bottom: 12px; }
	.instances-add { display: flex; gap: 8px; align-items: center; width: 100%; }
	.instances-add input { min-width: 0; flex: 1; }
	.instances-panel > summary span { min-width: 0; overflow-wrap: anywhere; }
	.instances-panel > summary .instances-warning { color: #ffb4b6; }
	.instances-list { display: flex; flex-direction: column; gap: 8px; }
	.instance-row { display: flex; gap: 8px; align-items: stretch; border: 1px solid #233028; border-radius: 12px; overflow: hidden; }
	.instance-row.selected { border-color: #70e49b66; background: #132018; }
	.instance-select { flex: 1; display: flex; gap: 10px; align-items: center; padding: 10px 12px; background: transparent; border: 0; color: #e9efe9; text-align: left; cursor: pointer; }
	.instance-dot { width: 8px; height: 8px; border-radius: 999px; background: #6b776f; flex: 0 0 auto; }
	.instance-dot.running { background: #70e49b; }
	.instance-dot.error { background: #ff7b7b; }
	.instance-name { font-weight: 600; }
	.instance-state { margin-left: auto; color: #9aa49c; font-size: 12px; text-transform: uppercase; letter-spacing: .04em; }
	.instance-actions { display: flex; gap: 6px; align-items: center; padding: 8px; border-left: 1px solid #233028; }
	.small-btn { padding: 6px 10px; border-radius: 8px; border: 1px solid #304038; background: #18221b; color: #dce7de; cursor: pointer; font-size: 12px; }
	.small-btn:disabled { opacity: .45; cursor: not-allowed; }
	.small-btn.muted { color: #aab5ad; }
	.small-btn.danger-text { color: #ffaaaa; border-color: #5a3030; }
	.rename-input { width: 160px; }
	.status-card { padding: 20px; }
	.status-heading strong { display: block; margin-top: 4px; font-size: 1.35rem; text-transform: capitalize; }
	.status-copy { margin-top: 3px; color: #718077; font-size: .78rem; }
	button { border: 0; border-radius: 10px; cursor: pointer; }
	button:disabled { cursor: not-allowed; opacity: .5; }
	.action { width: 100%; margin-top: 18px; padding: 13px; font-weight: 800; }
	.start { background: #70e49b; color: #07140c; }
	.stop { background: #3b2021; color: #ffb4b6; }
	.identity { margin-top: 18px; padding-top: 16px; border-top: 1px solid #202b24; }
	.identity-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
	.format-switch { display: flex; overflow: hidden; border: 1px solid #2a3930; border-radius: 8px; }
	.format-switch button { padding: 5px 9px; background: #0a0e0c; color: #718077; font-size: .68rem; font-weight: 600; }
	.format-switch button + button { border-left: 1px solid #2a3930; }
	.format-switch button.active { background: #70e49b; color: #07140c; }
	.copy { display: flex; width: 100%; align-items: center; gap: 12px; margin: 8px 0; padding: 10px; background: #0a0e0c; color: #d9e5dd; text-align: left; }
	.copy code { min-width: 0; overflow: hidden; font-size: .75rem; text-overflow: ellipsis; }
	.copy span { margin-left: auto; color: #70e49b; font-size: .75rem; }
	.qr { padding: 10px; margin-bottom: 12px; border-radius: 12px; background: #fff; }
	.qr :global(svg) { display: block; width: 100%; height: auto; }
	.share-actions { display: flex; gap: 8px; }
	.share-actions button { flex: 1; padding: 10px; background: #0a0e0c; border: 1px solid #2a3930; color: #d9e5dd; font-size: .8rem; font-weight: 600; }
	.reliability { display: flex; gap: 12px; align-items: center; margin-top: 18px; padding: 12px; border: 1px solid #514825; border-radius: 11px; background: #1c190d; }
	.reliability strong { color: #f0da76; font-size: .78rem; }
	.reliability p { margin-top: 2px; color: #a99f73; font-size: .7rem; line-height: 1.35; }
	.reliability button { flex: 0 0 auto; padding: 7px 10px; background: #f0da76; color: #1c190d; font-size: .7rem; font-weight: 700; }
	.error { margin-bottom: 12px; padding: 12px 14px; border: 1px solid #6b3034; border-radius: 10px; background: #261315; color: #ffb4b6; font-size: .82rem; overflow-wrap: anywhere; }
	.recovery { margin-bottom: 12px; padding: 12px 14px; border: 1px solid #5a4a1a; border-radius: 10px; background: #211d12; color: #f0c36a; font-size: .82rem; overflow-wrap: anywhere; }
	.recovery-error { color: #d9b8a0; font-size: .78rem; }
	form { margin: 0; }
	.panel { overflow: hidden; }
	.panel > summary { display: flex; align-items: center; padding: 16px 18px; cursor: pointer; list-style: none; }
	.panel > summary::-webkit-details-marker { display: none; }
	.panel > summary::after { content: '+'; margin-left: auto; color: #83a690; font-size: 1.35rem; font-weight: 300; transition: transform .15s ease; }
	.panel[open] > summary::after { transform: rotate(45deg); }
	.panel[open] > summary { border-bottom: 1px solid #202b24; }
	.panel > summary span { display: grid; gap: 3px; }
	.panel > summary strong { font-size: .9rem; }
	.panel > summary small { color: #68796e; font-size: .7rem; }
	.panel-content { padding: 16px; }
	.stats { display: grid; grid-template-columns: repeat(2, 1fr); gap: 8px; }
	.stats div { display: grid; gap: 4px; padding: 11px; border-radius: 9px; background: #0a0e0c; }
	.stats span, .log-heading { color: #718077; font-size: .68rem; }
	.stats strong { font-size: .86rem; }
	.log-heading { display: flex; align-items: center; margin: 18px 2px 8px; font-weight: 700; letter-spacing: .08em; text-transform: uppercase; }
	.live-label { margin-left: auto; color: #718077; font-size: .62rem; letter-spacing: normal; }
	.live-label.live { color: #70e49b; }
	.live-label.live::before { content: ''; display: inline-block; width: 5px; height: 5px; margin-right: 5px; border-radius: 50%; background: currentColor; }
	pre { max-height: 300px; margin: 0; overflow: auto; padding: 12px; border: 1px solid #202b24; border-radius: 9px; background: #070a08; color: #aebbb3; font: .65rem/1.5 ui-monospace, SFMono-Regular, Consolas, monospace; white-space: pre-wrap; overflow-wrap: anywhere; }
	.loading, .inline-error { color: #718077; font-size: .78rem; }
	.inline-error { color: #ffb4b6; }
	fieldset { display: grid; gap: 15px; margin: 0; padding: 16px; border: 0; }
	label { display: grid; gap: 7px; color: #b9c9bf; font-size: .82rem; }
	label em { color: #667a6d; font-style: normal; }
	input, textarea { width: 100%; border: 1px solid #2a3930; border-radius: 9px; outline: 0; background: #0a0e0c; color: #edf6f0; padding: 11px 12px; }
	input:focus, textarea:focus { border-color: #70e49b; box-shadow: 0 0 0 3px #70e49b18; }
	textarea { resize: vertical; }
	small { color: #667a6d; }
	.row { display: grid; grid-template-columns: 1fr 1fr; gap: 14px; align-items: end; }
	.toggle { display: flex; min-height: 42px; align-items: center; gap: 9px; }
	.toggle input { width: 18px; height: 18px; accent-color: #70e49b; }
	.identity-import { border-top: 1px solid #202b24; padding-top: 14px; }
	.identity-import summary { cursor: pointer; color: #83a690; font-size: .82rem; }
	.identity-import label { margin-top: 13px; }
	.danger-zone { display: grid; gap: 12px; margin-top: 16px; border-top: 1px solid #202b24; padding-top: 14px; }
	.danger-zone > strong { color: #ffb4b6; font-size: .72rem; font-weight: 700; letter-spacing: .12em; text-transform: uppercase; }
	.danger-row { display: flex; gap: 12px; align-items: center; justify-content: space-between; padding: 11px; border: 1px solid #4d2729; border-radius: 10px; background: #1a1011; }
	.danger-row strong { font-size: .8rem; }
	.danger-row small { display: block; margin-top: 2px; color: #a4757a; font-size: .68rem; line-height: 1.35; }
	.danger-row .danger { flex: 0 0 auto; padding: 8px 12px; background: #5c2125; color: #ffb4b6; font-size: .72rem; font-weight: 700; }
	.publish-relay-section { display: flex; gap: 12px; align-items: center; margin-top: 16px; padding: 12px; border: 1px solid #2a3930; border-radius: 11px; background: #0a0e0c; }
	.publish-relay-section strong { color: #d9e5dd; font-size: .82rem; }
	.publish-relay-section small { display: block; margin-top: 2px; color: #68796e; font-size: .7rem; line-height: 1.35; }
	.publish-relay-btn { flex: 0 0 auto; padding: 8px 14px; background: #70e49b; color: #07140c; font-size: .75rem; font-weight: 700; }
	.publish-relay-success { margin-top: 8px; color: #70e49b; font-size: .75rem; }
	@media (max-width: 390px) { .row { grid-template-columns: 1fr; } .reliability { align-items: flex-start; flex-direction: column; } }
	.relay-actions { display: flex; gap: 8px; margin-top: -4px; }
	.relay-action { flex: 1; padding: 10px 12px; border: 1px solid #2a3930; border-radius: 11px; background: #0a0e0c; color: #d9e5dd; font-size: .75rem; font-weight: 700; cursor: pointer; }
	.relay-action:hover { border-color: #3a5444; color: #a3f0bd; }
	.relay-browser { margin-top: 4px; border: 1px solid #2a3930; border-radius: 14px; background: #0a0e0c; overflow: hidden; }
	.relay-browser-header { display: flex; justify-content: space-between; gap: 12px; align-items: flex-start; padding: 14px; border-bottom: 1px solid #1d2922; }
	.relay-browser-header strong { display: block; font-size: .82rem; color: #d9e5dd; }
	.relay-browser-header small { display: block; margin-top: 2px; font-size: .7rem; color: #68796e; }
	.relay-close { padding: 8px 10px; border: 1px solid #2a3930; border-radius: 9px; background: transparent; color: #83a690; font-size: .72rem; font-weight: 700; cursor: pointer; }
	.relay-search { width: 100%; padding: 12px 14px; border: 0; border-bottom: 1px solid #1d2922; background: #0d1310; color: #edf6f0; font-size: .8rem; outline: none; }
	.relay-search::placeholder { color: #5f7066; }
	.relay-list { max-height: 320px; overflow: auto; }
	.relay-item { display: flex; gap: 12px; align-items: center; padding: 12px 14px; border-bottom: 1px solid #18211c; }
	.relay-item:last-child { border-bottom: 0; }
	.relay-item-info { min-width: 0; flex: 1; }
	.relay-item-top { display: flex; align-items: center; gap: 8px; margin-bottom: 2px; }
	.relay-item-info strong { font-size: .78rem; color: #d9e5dd; }
	.relay-item-info code { display: block; font-size: .68rem; color: #83a690; word-break: break-all; }
	.relay-item-info small { display: block; margin-top: 2px; font-size: .68rem; color: #68796e; line-height: 1.35; }
	.relay-badge { padding: 2px 6px; border-radius: 999px; background: #183024; color: #70e49b; font-size: .62rem; font-weight: 700; letter-spacing: .02em; }
	.relay-add { flex: 0 0 auto; padding: 8px 12px; border: 1px solid #2a3930; border-radius: 9px; background: #111916; color: #d9e5dd; font-size: .72rem; font-weight: 700; cursor: pointer; }
	.relay-add:hover { border-color: #70e49b; color: #70e49b; }
	.relay-add.added { background: #183024; border-color: #2f5a42; color: #70e49b; }
</style>
