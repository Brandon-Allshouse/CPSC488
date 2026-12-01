#!/usr/bin/env sh
# Creates the two test logins listed in the README ("Test logins") on YOUR local copy of BrainFeed:
# a normal user and an admin. Run it from the repo root with the app running (docker compose up).
#
#   sh scripts/create-test-accounts.sh
#
# Local development only: these passwords are published in the README, so never create these
# accounts on a server anyone else can reach. Running it twice is fine (existing accounts are kept).
set -eu

# Fixed to this machine on purpose, so the script can't be pointed at someone else's server.
API=http://127.0.0.1:7070
ORIGIN=http://localhost:5173

register() {
    # $1 email, $2 username, $3 password. 201 = created, 409 = already there; both are fine.
    status=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$API/api/auth/register" \
        -H "Origin: $ORIGIN" -H 'Content-Type: application/json' \
        -d "{\"email\":\"$1\",\"username\":\"$2\",\"password\":\"$3\"}") || status=000
    case "$status" in
        201) echo "Created $2 ($1)" ;;
        409) echo "$2 ($1) already exists" ;;
        000) echo "Can't reach the backend at $API. Start the app first: docker compose up -d" >&2; exit 1 ;;
        *)   echo "Couldn't create $2: HTTP $status" >&2; exit 1 ;;
    esac
}

register test@sru.edu testuser 'quiet lemon river walk'
register admin@sru.edu testadmin 'brave otter sings loudly'

# There's no endpoint that makes someone an admin (on purpose, see README "Admin accounts"), so
# it's done in the database directly.
docker compose exec -T db sh -c \
    "psql -q -U \"\$POSTGRES_USER\" -d \"\$POSTGRES_DB\" -c \"UPDATE users SET is_admin = true WHERE email = 'admin@sru.edu'\""
echo "testadmin is an admin. Log in at http://localhost:5173, then turn on two-step verification"
echo "on the Account page: the admin tools need it."
