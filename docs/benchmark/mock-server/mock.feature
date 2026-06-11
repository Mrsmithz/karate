Feature: Stateless benchmark mock

Scenario: pathMatches('/health') && methodIs('get')
  * def response = { ok: true }

Scenario: pathMatches('/echo') && methodIs('post')
  * def response = { received: request, worker: java.lang.Thread.currentThread().toString() }

Scenario:
  * def responseStatus = 404
  * def response = { error: 'not found' }
