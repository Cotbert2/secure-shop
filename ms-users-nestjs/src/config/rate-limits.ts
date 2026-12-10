export const DEFAULT_AUTH_ME_RATE_LIMIT_MAX = 1000;

/**
 * Decorator limits are resolved per request, before dependency injection is
 * available, so the validated environment is read here. The default matches
 * the one declared in the env schema.
 */
export const authMeRateLimit = (): number => {
  const configured = Number(process.env.AUTH_ME_RATE_LIMIT_MAX);
  return Number.isInteger(configured) && configured > 0 ? configured : DEFAULT_AUTH_ME_RATE_LIMIT_MAX;
};
