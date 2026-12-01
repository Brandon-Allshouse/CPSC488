# Creates the two test logins listed in the README ("Test logins") on YOUR local copy of BrainFeed:
# a normal user and an admin. Run it from the repo root with the app running (docker compose up).
#
#   powershell -ExecutionPolicy Bypass -File scripts\create-test-accounts.ps1
#
# Local development only: these passwords are published in the README, so never create these
# accounts on a server anyone else can reach. Running it twice is fine (existing accounts are kept).
$ErrorActionPreference = 'Stop'

# Fixed to this machine on purpose, so the script can't be pointed at someone else's server.
$api = 'http://127.0.0.1:7070'
$headers = @{ Origin = 'http://localhost:5173' }

function Register-TestAccount($email, $username, $password) {
    $body = @{ email = $email; username = $username; password = $password } | ConvertTo-Json
    try {
        Invoke-RestMethod -Method Post -Uri "$api/api/auth/register" -Headers $headers `
            -ContentType 'application/json' -Body $body | Out-Null
        Write-Output "Created $username ($email)"
    } catch {
        $response = $_.Exception.Response
        if ($null -eq $response) {
            Write-Error "Can't reach the backend at $api. Start the app first: docker compose up -d"
        }
        # 409 means the account is already there, which is fine
        if ([int]$response.StatusCode -eq 409) {
            Write-Output "$username ($email) already exists"
        } else {
            Write-Error "Couldn't create ${username}: HTTP $([int]$response.StatusCode)"
        }
    }
}

Register-TestAccount 'test@sru.edu' 'testuser' 'quiet lemon river walk'
Register-TestAccount 'admin@sru.edu' 'testadmin' 'brave otter sings loudly'

# There's no endpoint that makes someone an admin (on purpose, see README "Admin accounts"), so
# it's done in the database directly. The SQL goes in on stdin because Windows PowerShell strips
# quotes from arguments it passes to other programs.
"UPDATE users SET is_admin = true WHERE email = 'admin@sru.edu';" |
    docker compose exec -T db sh -c 'psql -q -U $POSTGRES_USER -d $POSTGRES_DB'
Write-Output 'testadmin is an admin. Log in at http://localhost:5173, then turn on two-step verification'
Write-Output 'on the Account page: the admin tools need it.'
