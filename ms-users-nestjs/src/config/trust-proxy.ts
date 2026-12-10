import { isIP } from 'node:net';

const KEYWORDS = new Set(['loopback', 'linklocal', 'uniquelocal']);

/**
 * Express treats a string `trust proxy` setting as a comma-separated list of
 * addresses and subnets, so a hop count must reach it as a number.
 * Returns undefined when proxy trust stays off.
 */
export function parseTrustProxy(value: string | undefined): number | string | undefined {
  const trimmed = value?.trim();
  if (!trimmed) return undefined;
  if (/^\d+$/.test(trimmed)) return Number(trimmed);
  return trimmed;
}

/** True for a hop count, or a list of IPs, CIDR subnets and Express keywords. */
export function isValidTrustProxy(value: string): boolean {
  const parsed = parseTrustProxy(value);
  if (parsed === undefined || typeof parsed === 'number') return true;

  return parsed.split(',').every((entry) => {
    const item = entry.trim();
    if (KEYWORDS.has(item)) return true;

    const [address, prefix, ...rest] = item.split('/');
    const family = isIP(address);
    if (family === 0 || rest.length > 0) return false;
    if (prefix === undefined) return true;
    return /^\d+$/.test(prefix) && Number(prefix) <= (family === 4 ? 32 : 128);
  });
}
