// Relays are user-configured in Settings; nothing is hardcoded here.

export function normalizeRelayUrl(url: string): string {
	return url.trim();
}

export function parseRelayInput(value: string): string[] {
	const seen = new Set<string>();
	const out: string[] = [];
	for (const raw of value.split(/[\n,]/)) {
		const relay = normalizeRelayUrl(raw);
		if (!relay || seen.has(relay)) continue;
		seen.add(relay);
		out.push(relay);
	}
	return out;
}