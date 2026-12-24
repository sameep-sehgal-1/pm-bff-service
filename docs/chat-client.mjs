// Browser example. Use one client per signed-in tab and a trusted API base URL.
export function createChatClient(base = "/back-office-ai-pm/api/v1") {
  let session;
  let pending;

  async function auth(path, body) {
    const response = await fetch(base + path, {
      method: "POST",
      credentials: "include",
      redirect: "error",
      cache: "no-store",
      headers: body ? {"Content-Type": "application/json"} : {"X-CSRF-Protection": "1"},
      body: body && JSON.stringify(body)
    });
    if (!response.ok) throw Object.assign(new Error("Authentication failed"), {status: response.status});
    if (response.status !== 204) return response.json();
  }

  async function signIn(username, password) {
    const {token, tenantId, tenantName, username: name} = await auth("/signin", {username, password});
    session = {token, tenantId};
    return {username: name, tenantId, tenantName};
  }

  async function chat(message, organization, signal) {
    const active = session;
    if (!active) throw new Error("Sign in first");
    const body = JSON.stringify(message);
    const send = token => fetch(base + "/chat/messages", {
      method: "POST",
      credentials: "omit",
      redirect: "error",
      signal,
      headers: {
        "Content-Type": "application/json",
        "Accept": "text/event-stream",
        Authorization: "Bearer " + token,
        tenant: active.tenantId,
        ...(organization && {"X-Org-Id": organization})
      },
      body
    });
    const original = active.token;
    const response = await send(original);
    // Do not replay an SSE stream once the server accepted the request.
    if (response.status !== 401 || session !== active) return response;
    await response.body?.cancel();
    if (active.token === original) {
      if (pending?.owner !== active) {
        const work = auth("/refresh").then(({token}) => {
          if (session === active) active.token = token;
        }).catch(error => {
          if (error.status === 401 && session === active) session = undefined;
          throw error;
        }).finally(() => {
          if (pending?.owner === active) pending = undefined;
        });
        pending = {owner: active, work};
      }
      await pending.work;
    }
    if (session !== active) throw new Error("Session changed");
    return send(active.token);
  }

  async function logout() {
    session = undefined;
    await auth("/logout");
  }

  return {signIn, chat, logout};
}
