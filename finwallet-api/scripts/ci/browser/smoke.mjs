import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdir, readFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import { firefox } from "playwright";

const { url, ca, sender, recipient, upstream } = JSON.parse(await readFile(process.argv[2], "utf8"));
const profile = join(dirname(ca), "firefox-profile");
let context;
let stage = "browser trust and startup";
try {
  await mkdir(profile, { mode: 0o700 });
  execFileSync("certutil", ["-N", "-d", "sql:" + profile, "--empty-password"], { timeout: 20000 });
  execFileSync(
    "certutil", ["-A", "-d", "sql:" + profile, "-n", "FinWallet smoke CA", "-t", "C,,", "-i", ca],
    { timeout: 20000 },
  );
  context = await firefox.launchPersistentContext(profile, { timeout: 30_000 });
  let directSpring = false;
  await context.route("**/*", (route) => {
    const origin = new URL(route.request().url()).origin;
    if (origin === new URL(upstream).origin) directSpring = true;
    return origin === url ? route.continue() : route.abort();
  });
  const page = await context.newPage();
  page.setDefaultTimeout(15_000);
  const open = async (path) => {
    const response = await page.goto(url + path);
    assert.equal(response.status(), 200);
  };
  const login = async ({ email, password }) => {
    await page.getByLabel("Email", { exact: true }).fill(email);
    await page.locator("#password").fill(password);
    await page.getByRole("button", { name: "Sign in", exact: true }).click();
    await page.waitForURL("**/overview");
  };
  const namedAmount = (amount) => page.getByText(amount, { exact: true }).first();

  stage = "protected route and session";
  await open("/overview");
  await page.waitForURL("**/login**");
  await login(sender);
  await namedAmount("RM 8.00").waitFor();
  const cookies = await context.cookies(url);
  const session = cookies.find(({ name }) => name === "finwallet_session");
  assert(session?.secure && session.httpOnly && session.sameSite === "Lax"
    && session.domain === "127.0.0.1" && session.path === "/");
  assert(!cookies.some(({ name }) => name === "finwallet_refresh"));
  const browserState = await page.evaluate(() =>
    [document.cookie, document.documentElement.innerHTML, JSON.stringify(localStorage), JSON.stringify(sessionStorage)].join("\n"),
  );
  assert(!browserState.includes(session.value) && !browserState.includes(upstream));
  assert(!/eyJ[\w-]+\.eyJ[\w-]+\.[\w-]+/.test(browserState));
  console.log("BROWSER protected-session");

  stage = "transfer and activity";
  await open("/transfer");
  await page.getByLabel("Recipient email").fill(recipient.email);
  await page.getByLabel("Amount", { exact: true }).fill("1.25");
  await page.getByRole("button", { name: "Review transfer" }).click();
  await page.getByRole("button", { name: "Confirm and send" }).click();
  await page.getByText("Transfer sent", { exact: true }).waitFor();
  await open("/transactions");
  await page.getByText("−RM 1.25", { exact: true }).waitFor();
  console.log("BROWSER transfer-history");

  stage = "logout and account switch";
  await page.getByRole("button", { name: "Log out", exact: true }).first().click();
  await page.waitForURL("**/login**");
  assert(!(await context.cookies(url)).some(({ name }) => name === "finwallet_session"));
  await open("/overview");
  await page.waitForURL("**/login**");
  await login(recipient);
  await namedAmount("RM 3.25").waitFor();
  assert.equal(await page.getByText("RM 6.75", { exact: true }).count(), 0);
  await open("/transactions");
  await page.getByText("+RM 1.25", { exact: true }).waitFor();
  assert.equal(await page.getByText("+RM 10.00", { exact: true }).count(), 0);
  assert(!directSpring);
  console.log("BROWSER logout-isolation");
} catch (error) {
  if (process.env.CI_KEEP_LOCAL_LOGS === "1" && process.env.GITHUB_ACTIONS !== "true") console.error(error);
  console.error(`Browser scenario failed at: ${stage}`);
  process.exitCode = 1;
} finally {
  await context?.close();
}
