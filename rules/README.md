# Routing Rules Reference

Contains domain suffix and exact domain rules for streaming proxies. Internal catalog and media CDN nodes are obfuscated at runtime via `AuraSecurityGuard` and are never exposed in plaintext documentation.

## Public Update Endpoints

| Match Type | Domain / Suffix | Purpose |
| --- | --- | --- |
| Exact | `api.github.com` | Release update metadata |
| Exact | `github.com` | Release page opened in external browser |
