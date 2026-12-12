#!/usr/bin/env bash
# Operations of the production stack on the EC2 instance:   sudo careplan <command>
#
#   deploy <commit>   check out that commit, read the settings from SSM, pull its images and start
#   status            container state
#   logs [service]    last 200 lines (add -f to follow)
#   backup            dump both databases to the backup bucket
#   restore <name>    replace both databases with a backup
#   rotate <NAME>     put a replaced password into use (first: put-secrets.ps1 -Replace NAME on your computer)
#   dns               point the DuckDNS name at this machine (runs at every boot)
#   dns clear         point it at 127.0.0.1 (runs at every shutdown)
#   install           set up the DNS update at boot and shutdown, and the automatic shutdown
#
# CAREPLAN_ETC, CAREPLAN_REPO, CAREPLAN_SYSTEMD and CAREPLAN_RUN exist so that the script can be tried outside the
# instance.
set -euo pipefail

ETC="${CAREPLAN_ETC:-/etc/careplan}"
REPO="${CAREPLAN_REPO:-/opt/careplan}"
SYSTEMD="${CAREPLAN_SYSTEMD:-/etc/systemd/system}"
RUN="${CAREPLAN_RUN:-/run/careplan}" # held in memory; emptied at every boot
SSM_PATH=/careplan/prod
export PATH="${PATH}:/snap/bin"

die() {
  echo "careplan: $*" >&2
  exit 1
}

# A value from /etc/careplan/config (written at the first boot).
config() {
  sed -n "s/^$1=//p" "${ETC}/config" | head -n 1
}

parameter() {
  aws ssm get-parameter --name "${SSM_PATH}/$1" --with-decryption \
    --query Parameter.Value --output text --region "$(config AWS_REGION)"
}

# ghcr.io/<owner>/<repository>, lower case, as the publish workflow names the images.
image_prefix() {
  config REPO_URL | sed -E 's#^https://github.com/##; s#\.git$##; s#/$##' | tr '[:upper:]' '[:lower:]' | sed 's#^#ghcr.io/#'
}

compose() {
  (cd "${REPO}" && docker compose --env-file "${ETC}/env" \
    -f docker-compose.prod.yml -f deploy/aws/compose.images.yml "$@")
}

# Writes /etc/careplan/env (root only) from the parameters. Nothing is printed.
render_env() {
  local tag="$1" values name value required
  values="$(aws ssm get-parameters-by-path --path "${SSM_PATH}" --with-decryption \
    --query 'Parameters[].[Name,Value]' --output text --region "$(config AWS_REGION)")" ||
    die "cannot read the parameters under ${SSM_PATH}"
  (
    umask 077
    {
      while IFS=$'\t' read -r name value; do
        name="${name##*/}"
        case "${name}" in PROD_*) printf '%s=%s\n' "${name}" "${value}" ;; esac
      done <<< "${values}"
      echo "PROD_BIND_ADDRESS=0.0.0.0"
      echo "PROD_IMAGE_PREFIX=$(image_prefix)"
      echo "PROD_IMAGE_TAG=${tag}"
    } > "${ETC}/env.new"
  )
  # The compose files are the list of what is required.
  required="$(cat "${REPO}/docker-compose.prod.yml" "${REPO}/deploy/aws/compose.images.yml" |
    grep -v '^[[:space:]]*#' | grep -oE '\$\{PROD_[A-Z0-9_]+' | cut -c3- | sort -u)"
  for name in ${required}; do
    grep -qE "^${name}=." "${ETC}/env.new" || die "parameter ${SSM_PATH}/${name} is missing (run deploy/aws/put-secrets.ps1)"
  done
  mv "${ETC}/env.new" "${ETC}/env"
}

deploy() {
  local ref="${1:-}" sha
  [ -n "${ref}" ] || die "usage: careplan deploy <commit>"
  git -C "${REPO}" fetch --quiet origin
  sha="$(git -C "${REPO}" rev-parse --verify --quiet "${ref}^{commit}")" || die "unknown commit: ${ref}"
  git -C "${REPO}" checkout --quiet --detach "${sha}"
  # The checkout may have changed this script: continue with the version of that commit.
  exec bash "${REPO}/deploy/aws/server/careplan.sh" start "${sha}"
}

start() {
  local sha="$1" prefix wanted built
  render_env "${sha}"
  prefix="$(image_prefix)"
  compose pull
  # The web application has its public address baked in; refuse an image made for another one.
  wanted="https://$(sed -n 's/^PROD_DOMAIN=//p' "${ETC}/env")"
  built="$(docker image inspect --format '{{ index .Config.Labels "org.careplan.public-url" }}' "${prefix}-web:${sha}")"
  [ "${built}" = "${wanted}" ] ||
    die "the web image of ${sha} was built for ${built}, not ${wanted}: publish the images again with the right domain"
  compose up -d --no-build --remove-orphans --wait --wait-timeout 600
  echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) ${sha}" >> "${ETC}/releases"
  echo "deployed ${sha}"
}

backup() {
  local name directory
  name="$(date -u +%Y%m%dT%H%M%SZ)"
  umask 077
  directory="$(mktemp -d)"
  # shellcheck disable=SC2064 # expand now: the variable is local
  trap "rm -rf '${directory}'" EXIT
  compose exec -T postgres pg_dump -U careplan_user -d careplan -Fc > "${directory}/careplan.dump"
  compose exec -T keycloak-db pg_dump -U keycloak -d keycloak -Fc > "${directory}/keycloak.dump"
  aws s3 cp "${directory}" "s3://$(config BACKUP_BUCKET)/backups/${name}/" --recursive \
    --region "$(config AWS_REGION)" --only-show-errors
  echo "backup ${name}"
}

# restore_database <service> <user> <database> <dump>
restore_database() {
  compose exec -T "$1" dropdb --maintenance-db=postgres --force -U "$2" "$3"
  compose exec -T "$1" createdb --maintenance-db=postgres -U "$2" "$3"
  compose exec -T "$1" pg_restore -U "$2" -d "$3" --exit-on-error < "$4"
}

restore() {
  local name="${1:-}" directory answer file
  [[ "${name}" =~ ^[0-9]{8}T[0-9]{6}Z$ ]] || die "usage: careplan restore <name>, for example 20261215T093000Z"
  umask 077
  directory="$(mktemp -d)"
  # shellcheck disable=SC2064
  trap "rm -rf '${directory}'" EXIT
  for file in careplan.dump keycloak.dump; do
    aws s3 cp "s3://$(config BACKUP_BUCKET)/backups/${name}/${file}" "${directory}/${file}" \
      --region "$(config AWS_REGION)" --only-show-errors
    [ -s "${directory}/${file}" ] || die "${file} of backup ${name} is empty or missing"
  done
  read -r -p "This replaces BOTH databases with backup ${name}. Type restore to continue: " answer
  [ "${answer}" = restore ] || die "cancelled, nothing changed"
  compose stop web backend keycloak
  restore_database postgres careplan_user careplan "${directory}/careplan.dump"
  restore_database keycloak-db keycloak keycloak "${directory}/keycloak.dump"
  compose up -d --no-build --wait --wait-timeout 600
  echo "restored ${name}"
}

# kcadm inside the Keycloak container.
kcadm() {
  compose exec -T keycloak /opt/keycloak/bin/kcadm.sh "$@" --config /tmp/kcadm.config
}

# set_database_password <service> <user> <database> <password>   (the statement goes in on standard input)
set_database_password() {
  printf "ALTER USER %s WITH PASSWORD '%s';\n" "$2" "$4" |
    compose exec -T "$1" psql --quiet -v ON_ERROR_STOP=1 -U "$2" -d "$3"
}

# Changing a parameter changes nothing by itself: the databases and Keycloak keep the password they were created with.
rotate() {
  local name="${1:-}" new old admin tag
  case "${name}" in
    PROD_DB_PASSWORD | PROD_KEYCLOAK_DB_PASSWORD | PROD_KEYCLOAK_ADMIN_PASSWORD | \
      PROD_ASSISTANT_PASSWORD | PROD_PHARMACIST_PASSWORD | PROD_METRICS_PASSWORD) ;;
    *) die "usage: careplan rotate <PROD_..._PASSWORD>" ;;
  esac
  tag="$(sed -n 's/^PROD_IMAGE_TAG=//p' "${ETC}/env")"
  old="$(sed -n "s/^${name}=//p" "${ETC}/env")"
  new="$(parameter "${name}")"
  [ "${new}" != "${old}" ] || die "${name} has not changed: run put-secrets.ps1 -Replace ${name} first"
  [[ "${new}" =~ ^[A-Za-z0-9]+$ ]] || die "${name} may hold letters and digits only"
  case "${name}" in
    PROD_DB_PASSWORD) set_database_password postgres careplan_user careplan "${new}" ;;
    PROD_KEYCLOAK_DB_PASSWORD) set_database_password keycloak-db keycloak keycloak "${new}" ;;
    PROD_METRICS_PASSWORD) ;; # only the backend holds it, and it is recreated below
    *)
      admin="$(sed -n 's/^PROD_KEYCLOAK_ADMIN_USER=//p' "${ETC}/env")"
      kcadm config credentials --server http://localhost:8080 --realm master --user "${admin}" \
        --password "$(sed -n 's/^PROD_KEYCLOAK_ADMIN_PASSWORD=//p' "${ETC}/env")"
      case "${name}" in
        PROD_KEYCLOAK_ADMIN_PASSWORD) kcadm set-password -r master --username "${admin}" --new-password "${new}" ;;
        PROD_ASSISTANT_PASSWORD) kcadm set-password -r careplan --username assistant --new-password "${new}" ;;
        PROD_PHARMACIST_PASSWORD) kcadm set-password -r careplan --username pharmacist --new-password "${new}" ;;
      esac
      ;;
  esac
  render_env "${tag}"
  compose up -d --no-build --wait --wait-timeout 600
  echo "${name} rotated"
}

# The public address is released when the instance stops and later goes to another AWS customer. A name that still
# points there could be used to get a certificate for it and serve a false sign-in page, so the shutdown clears it.
dns() {
  local action="${1:-}" address="" domain="" token="" answer attempt cache="${RUN}/dns"
  case "${action}" in
    "") ;; # empty address: DuckDNS takes the one the request comes from
    clear)
      address=127.0.0.1
      # At shutdown, use what was read at boot: then only curl and the network are needed.
      if [ -r "${cache}" ]; then
        { read -r domain && read -r token; } < "${cache}" || true
      fi
      ;;
    *) die "usage: careplan dns [clear]" ;;
  esac
  [ -n "${domain}" ] || domain="$(parameter PROD_DOMAIN)"
  case "${domain}" in
    *.duckdns.org) ;;
    *)
      echo "${domain} is not a DuckDNS name; nothing to update"
      return 0
      ;;
  esac
  [ -n "${token}" ] || token="$(parameter DUCKDNS_TOKEN)"
  (
    umask 077
    mkdir -p "${RUN}"
    printf '%s\n%s\n' "${domain}" "${token}" > "${cache}"
  )
  for attempt in 1 2 3 4 5 6; do
    # The URL (with the token) goes to curl on standard input, so it is not visible in the process list.
    answer="$(printf 'url = "https://www.duckdns.org/update?domains=%s&token=%s&ip=%s"\n' \
      "${domain%.duckdns.org}" "${token}" "${address}" | curl --silent --max-time 10 --config -)" || answer=""
    if [ "${answer}" = OK ]; then
      echo "DNS record of ${domain} updated${address:+ to ${address}}"
      return 0
    fi
    sleep 5
  done
  die "DuckDNS did not accept the update after ${attempt} attempts (check the token and the subdomain)"
}

install_units() {
  local hours
  hours="$(config AUTO_STOP_HOURS)"
  cat > "${SYSTEMD}/careplan-dns.service" <<'UNIT'
[Unit]
Description=Point the DuckDNS name at this machine
Wants=network-online.target
After=network-online.target snapd.seeded.service

[Service]
Type=oneshot
# Stays "active", so that systemd runs ExecStop when the machine shuts down, while the network is still up.
RemainAfterExit=yes
ExecStart=/usr/local/bin/careplan dns
ExecStop=/usr/local/bin/careplan dns clear
TimeoutStopSec=60

[Install]
WantedBy=multi-user.target
UNIT
  cat > "${SYSTEMD}/careplan-autostop.service" <<'UNIT'
[Unit]
Description=Shut down so that the demo machine is not left running

[Service]
Type=oneshot
ExecStart=/usr/sbin/shutdown -h now
UNIT
  cat > "${SYSTEMD}/careplan-autostop.timer" <<UNIT
[Unit]
Description=Automatic shutdown ${hours} hours after boot

[Timer]
OnActiveSec=${hours}h

[Install]
WantedBy=timers.target
UNIT
  systemctl daemon-reload
  systemctl enable careplan-dns.service
  systemctl restart careplan-dns.service || echo "careplan: the DNS update failed; see: journalctl -u careplan-dns"
  if [ "${hours}" -gt 0 ]; then
    systemctl enable --now careplan-autostop.timer
  else
    systemctl disable --now careplan-autostop.timer || true
  fi
}

main() {
  [ "$(id -u)" = 0 ] || [ -n "${CAREPLAN_ETC:-}" ] || die "run with sudo"
  local command="${1:-}"
  [ $# -eq 0 ] || shift
  case "${command}" in
    deploy) deploy "$@" ;;
    start) start "$@" ;;
    status) compose ps ;;
    logs) compose logs --tail 200 "$@" ;;
    backup) backup ;;
    restore) restore "$@" ;;
    rotate) rotate "$@" ;;
    dns) dns "$@" ;;
    install) install_units ;;
    *) die "usage: careplan deploy <commit> | status | logs [service] | backup | restore <name> | rotate <NAME> | dns [clear] | install" ;;
  esac
}

# One line, so that bash has read all of it before a checkout can change this file.
main "$@"; exit
