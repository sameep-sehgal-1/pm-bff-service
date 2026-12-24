# Testing the chat API

Follow the [deployment guide](../README.md) first. These Bash examples require jq. Use an existing active account in any active tenant. Optionally set ORG to forward an organization ID. Avoid shell tracing and verbose HTTP output.

```bash
jar=$(mktemp)
trap 'rm -f "$jar"' EXIT
base=http://localhost:8081/back-office-ai-pm/api/v1
read -r -p "Username: " username
read -rs -p "Password: " password
response=$(printf %s "$password" | jq -Rs --arg username "$username" '{username:$username,password:.}' |
  curl -fsS -c "$jar" -H "Content-Type: application/json" --data-binary @- "$base/signin")
unset password
TOKEN=$(jq -er .token <<<"$response")
TENANT=$(jq -er .tenantId <<<"$response")
unset response
```

Pass credential headers on standard input to keep them out of curl arguments.

```bash
chat() {
  printf 'Authorization: Bearer %s\ntenant: %s\nX-Org-Id: %s\n' "$TOKEN" "$TENANT" "${ORG:-}" |
    curl -N -sS -H @- -H 'Content-Type: application/json' -H 'Accept: text/event-stream' \
      -d "$1" "$base/chat/messages"
}
chat '{"message":"Recommend a policy for missed fraud."}'
chat '{"message":"trigger:no-change"}'
TOKEN=$(curl -fsS -X POST -b "$jar" -H "X-CSRF-Protection: 1" "$base/refresh" | jq -er .token)
chat '{"message":"Continue with the refreshed access token."}'
curl -fsS -X POST -b "$jar" -c "$jar" -H "X-CSRF-Protection: 1" "$base/logout"
unset TOKEN
```

The second example uses the mock agent. See the [chat guide](CHAT_API_GUIDE.md) for additional payloads, history and stream examples. A missing or expired credential returns 401. A valid token with the tenant header missing or incorrect returns 403.
