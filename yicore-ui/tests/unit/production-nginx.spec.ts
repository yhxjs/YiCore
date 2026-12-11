/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'

import { describe, expect, it } from 'vitest'

const config = readFileSync(resolve(process.cwd(), '..', 'docker/ui/nginx.conf'), 'utf8')
const staticLocation = config.match(
  /location ~\* \\\.[^{]+\{(?<body>[\s\S]*?)\n    \}/
)?.groups?.body
const entryLocation = config.match(
  /location = \/index\.html \{(?<body>[\s\S]*?)\n    \}/
)?.groups?.body

describe('production UI nginx configuration', () => {
  it('allows synchronous webhook executions to finish within the legal chain budget', () => {
    const webhook = config.slice(config.indexOf('location ^~ /api/webhook/')).split('\n    }')[0] || ''
    const timeoutSeconds = Number(webhook.match(/proxy_read_timeout (\d+)s;/)?.[1])
    // ExecutionLimits permits ten minutes; retain an additional finalization margin.
    expect(timeoutSeconds * 1000).toBeGreaterThan(600_000)
  })

  it('does not advertise an unconfirmed private vulnerability reporting channel', () => {
    const security = config.slice(config.indexOf('location = /.well-known/security.txt')).split('\n    }')[0] || ''
    expect(security).toContain('return 404;')
    expect(security).not.toContain('Contact:')
    const policy = readFileSync(resolve(process.cwd(), '..', 'SECURITY.md'), 'utf8')
    expect(policy).toContain('/.well-known/security.txt')
    expect(policy).toContain('404')
  })

  it('denies framing at server scope and inside every location that sets headers', () => {
    const policies = Array.from(config.matchAll(/add_header Content-Security-Policy "([^"]+)" always;/g))
      .map(match => match[1])
    expect(policies).toHaveLength(3)
    for (const policy of policies) {
      expect(policy).toContain("frame-ancestors 'none'")
      expect(policy).toContain("script-src 'self'")
      expect(policy).toContain("object-src 'none'")
      expect(policy).toContain("base-uri 'none'")
      expect(policy).not.toContain('unsafe-inline')
      expect(policy).not.toContain('unsafe-eval')
    }
    expect(config).toMatch(/^    add_header X-Frame-Options "DENY" always;$/m)
    // 次级安全头：nosniff 防 MIME 嗅探、Referrer-Policy 收敛外泄面；
    // add_header 继承语义要求所有出现 add_header 的 location 都重复声明
    expect(config).toMatch(/^    add_header X-Content-Type-Options "nosniff" always;$/m)
    expect(config).toMatch(/^    add_header Referrer-Policy "strict-origin-when-cross-origin" always;$/m)
    expect(config.match(/add_header X-Content-Type-Options/g)).toHaveLength(3)
    expect(config.match(/add_header Referrer-Policy/g)).toHaveLength(3)
    expect(staticLocation).toContain(`Content-Security-Policy "${policies[0]}" always;`)
    expect(staticLocation).toContain('add_header X-Frame-Options "DENY" always;')
    expect(staticLocation).toContain('add_header X-Content-Type-Options "nosniff" always;')
    expect(staticLocation).toContain('add_header Referrer-Policy "strict-origin-when-cross-origin" always;')
    expect(entryLocation).toContain(`Content-Security-Policy "${policies[0]}" always;`)
    expect(entryLocation).toContain('add_header X-Frame-Options "DENY" always;')
    expect(entryLocation).toContain('add_header X-Content-Type-Options "nosniff" always;')
    expect(entryLocation).toContain('add_header Referrer-Policy "strict-origin-when-cross-origin" always;')
  })

  it('revalidates the SPA entry document but keeps hashed assets immutable', () => {
    expect(entryLocation).toContain('add_header Cache-Control "no-cache";')
    expect(staticLocation).toContain(
      'add_header Cache-Control "public, max-age=604800, immutable";'
    )
    // expires 会额外发一个 Cache-Control: max-age，与上面那条重复
    expect(staticLocation).not.toContain('expires ')
  })

  it('serves precompressed assets with cache negotiation', () => {
    expect(config).toMatch(/^    gzip_static on;$/m)
    expect(config).toMatch(/^    gzip_vary on;$/m)
  })

  it('shares application body limits without allowing asset regexes to bypass API locations', () => {
    for (const [path, variable] of [
      ['/api/engine/', 'YICORE_ENGINE_MAX_BODY_BYTES'],
      ['/api/webhook/', 'YICORE_WEBHOOK_MAX_REQUEST_BYTES']
    ]) {
      const body = config.slice(config.indexOf(`location ^~ ${path} {`)).split('\n    }')[0]
      expect(body).toContain(`client_max_body_size \${${variable}};`)
      expect(body).toContain('proxy_pass http://yicore-server:8714;')
    }
    const compose = readFileSync(resolve(process.cwd(), '..', 'docker-compose.yml'), 'utf8')
    expect(compose.match(/YICORE_ENGINE_MAX_BODY_BYTES: \$\{YICORE_ENGINE_MAX_BODY_BYTES:-5242880\}/g)).toHaveLength(2)
    expect(compose.match(/YICORE_WEBHOOK_MAX_REQUEST_BYTES: \$\{YICORE_WEBHOOK_MAX_REQUEST_BYTES:-1048576\}/g)).toHaveLength(2)
    const main = readFileSync(resolve(process.cwd(), '..', 'docker/ui/nginx-main.conf'), 'utf8')
    expect(main).toContain('include /var/cache/nginx/conf.d/*.conf;')
    const prepare = readFileSync(resolve(process.cwd(), '..', 'docker/ui/15-validate-body-limits.sh'), 'utf8')
    expect(prepare).toContain('mkdir -p "$NGINX_ENVSUBST_OUTPUT_DIR"')
  })
})
