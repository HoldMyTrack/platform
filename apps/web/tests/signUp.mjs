// A test account made on the /signup page's form, the only way to make one
// (docs/SPEC.md FR-1.1), then signed in through the JSON API, whose session cookie the
// request's context keeps. The form is refused unless its Origin is the app's own
// (APP_BASE_URL); an address already taken is refused too, which a fixed test account
// expects on every run after its first.
const APP_BASE = process.env.APP_BASE_URL ?? 'http://localhost:5173';

export async function signUpAndIn(request, apiBase, email, password) {
  const signup = await request.post(`${apiBase}/signup`, {
    form: { email, password },
    headers: { Origin: APP_BASE },
    maxRedirects: 0,
  });
  if (signup.status() !== 303 && signup.status() !== 409) {
    throw new Error(`signup failed: ${signup.status()} ${await signup.text()}`);
  }
  const login = await request.post(`${apiBase}/v2/auth/login`, { data: { email, password } });
  if (!login.ok()) throw new Error(`login failed: ${login.status()} ${await login.text()}`);
}
