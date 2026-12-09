#!/usr/bin/env bash
# Checks docker-compose.prod.yml without starting anything: it only ever runs `docker compose config`.
#
#   every required variable stops the configuration when it is missing or empty, and no variable has a default
#   only the web service publishes ports, and only 80 and 443
#   own project name and volumes, no container_name, so it cannot collide with the development stack
#   mock LLM, Kafka queue, allowed origin = public address, terse PostgreSQL error log
#
# The rendered configuration contains the values of all variables, so it is never printed. The check works on a copy
# of the compose file in an empty directory with made-up values, and removes PROD_* and COMPOSE_* from the
# environment: neither a .env / .env.prod file nor the caller's shell can supply a real value.
# Shared by GitHub Actions and the Jenkinsfile. Needs docker with the compose plugin, and node.
#   bash ci/check-prod-compose.sh
set -eu

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT
cp "${root}/docker-compose.prod.yml" "${work}/docker-compose.prod.yml"

for name in $(compgen -e); do
  case "${name}" in
    PROD_* | COMPOSE_*) unset "${name}" ;;
  esac
done

fail() {
  echo "::error::$1"
  exit 1
}

# The file without comment lines.
body="$(grep -v '^[[:space:]]*#' "${work}/docker-compose.prod.yml")"

# 1. No interpolation other than ${PROD_NAME:?message}. "$$" is a literal dollar sign for the container.
others="$(printf '%s\n' "${body}" | sed 's/\$\$//g' | grep -oE '\$(\{[^}]*\}?|[A-Za-z_][A-Za-z0-9_]*)' \
  | grep -vE '^\$\{PROD_[A-Z0-9_]+:\?[^}]*\}$' || true)"
[ -z "${others}" ] || fail "docker-compose.prod.yml may only use \${PROD_NAME:?message}; found: ${others}"

required="$(printf '%s\n' "${body}" | grep -oE '\$\{PROD_[A-Z0-9_]+' | cut -c3- | sort -u)"
[ -n "${required}" ] || fail "No required variable found in docker-compose.prod.yml; is the check still reading it?"

compose() {
  docker compose --env-file "${work}/env" -f "${work}/docker-compose.prod.yml" "$@"
}

# write_env [variable to break] [absent|empty]
write_env() {
  local name value
  : > "${work}/env"
  for name in ${required}; do
    case "${name}" in
      PROD_DOMAIN) value=careplan.invalid ;;
      PROD_TLS) value=internal ;;
      PROD_BIND_ADDRESS) value=127.0.0.1 ;;
      *) value=made-up-value ;;
    esac
    if [ "${name}" = "${1:-}" ]; then
      [ "${2}" = empty ] && echo "${name}=" >> "${work}/env"
      continue
    fi
    echo "${name}=${value}" >> "${work}/env"
  done
}

# 2. Complete values are accepted; each variable that is missing or empty is refused.
write_env
compose config --quiet || fail "docker compose config rejects the file even with every variable set."
for name in ${required}; do
  for mode in absent empty; do
    write_env "${name}" "${mode}"
    if compose config --quiet > /dev/null 2> "${work}/stderr"; then
      fail "${name} is ${mode}, but the configuration was still accepted."
    fi
    grep -q "${name}" "${work}/stderr" || fail "${name} is ${mode}: refused, but not because of ${name}."
  done
  echo "ok: ${name} is required"
done

# 3. The template names every variable, leaves every password empty, and as it is cannot start the stack.
example="${root}/.env.prod.example"
for name in ${required}; do
  grep -qE "^${name}=" "${example}" || fail ".env.prod.example has no line for ${name}."
done
if grep -qE '^PROD_[A-Z0-9_]*PASSWORD=[^[:space:]]' "${example}"; then
  fail ".env.prod.example must not contain a password."
fi
cp "${example}" "${work}/env"
if compose config --quiet > /dev/null 2>&1; then
  fail "The unchanged .env.prod.example is accepted; passwords must have no default."
fi
echo "ok: .env.prod.example is complete and holds no password"

# 4. The rendered result. It is written to the temporary directory only and read by the script below, which prints
#    names, never values.
write_env
compose config --format json > "${work}/rendered.json"
node - "${work}/rendered.json" <<'EOF'
const config = JSON.parse(require('fs').readFileSync(process.argv[2], 'utf8'))
const problems = []
const expect = (ok, what) => { if (!ok) problems.push(what) }
const url = 'https://careplan.invalid'

expect(config.name === 'careplan-prod', 'the project name must be careplan-prod')
const published = []
for (const [name, service] of Object.entries(config.services)) {
  expect(!service.container_name, `${name}: container_name is not allowed`)
  expect(!service.network_mode, `${name}: network_mode is not allowed`)
  expect(!service.env_file, `${name}: env_file is not allowed`)
  for (const port of service.ports || []) published.push(`${name}:${port.published}->${port.target}`)
  for (const volume of service.volumes || []) {
    if (volume.type !== 'bind') continue
    expect(volume.read_only === true && volume.source.replace(/\\/g, '/').endsWith('/keycloak/careplan-realm.json'),
      `${name}: the only bind mount allowed is the read-only realm file`)
  }
}
expect(published.sort().join(' ') === 'web:443->443 web:80->80',
  `only web may publish ports, 80 and 443; found: ${published.join(' ') || 'none'}`)
for (const [key, volume] of Object.entries(config.volumes || {})) {
  expect(!volume.external && volume.name === `careplan-prod_${key}`, `volume ${key} must belong to this project`)
}
for (const [key, network] of Object.entries(config.networks || {})) {
  expect(!network.external && network.name === `careplan-prod_${key}`, `network ${key} must belong to this project`)
}

const { backend, keycloak, web, postgres } = config.services
const env = backend.environment
expect(env.LLM_MOCK_ENABLED === 'true' && env.LLM_PROVIDER === 'local', 'backend: the LLM must be the local mock')
expect(!Object.keys(env).some((key) => /API_KEY/.test(key)), 'backend: no API key may be configured')
expect(env.CAREPLAN_QUEUE_TYPE === 'kafka', 'backend: CAREPLAN_QUEUE_TYPE must be kafka')
expect(env.CAREPLAN_ALLOWED_ORIGINS === url, 'backend: CAREPLAN_ALLOWED_ORIGINS must be https://<PROD_DOMAIN>')
expect(env.KEYCLOAK_ISSUER_URI === `${url}/realms/careplan`, 'backend: the issuer must be on https://<PROD_DOMAIN>')
expect(keycloak.command[0] === 'start', 'keycloak must run in production mode (start)')
expect(keycloak.environment.KC_HOSTNAME === url, 'keycloak: KC_HOSTNAME must be https://<PROD_DOMAIN>')
expect(keycloak.environment.CAREPLAN_APP_URL === url, 'keycloak: CAREPLAN_APP_URL must be https://<PROD_DOMAIN>')
expect(web.build.args.VITE_KEYCLOAK_URL === url, 'web: VITE_KEYCLOAK_URL must be https://<PROD_DOMAIN>')
expect(web.build.dockerfile === 'Dockerfile.prod', 'web must be built from Dockerfile.prod')
expect(postgres.command.includes('log_error_verbosity=terse'), 'postgres: log_error_verbosity=terse is required')

if (problems.length) {
  for (const problem of problems) console.log(`::error::${problem}`)
  process.exit(1)
}
console.log('ok: ports, isolation and fixed settings')
EOF
echo "docker-compose.prod.yml passed"
