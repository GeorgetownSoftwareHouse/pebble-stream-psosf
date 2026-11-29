// Copyright 2026 Georgetown Software House, Inc.
// SPDX-License-Identifier: Apache-2.0
//
// Serves the repository over HTTP and runs test/browser/index.html in
// Chromium, Firefox and WebKit with Playwright. Exits non-zero on any failure.
//   npm run test:browser        (after: npx playwright install --with-deps)

import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { extname, join, normalize } from "node:path";
import { chromium, firefox, webkit } from "playwright";

const root = process.cwd();
const types = { ".html": "text/html", ".js": "text/javascript", ".json": "application/json", ".psosf": "application/octet-stream" };

const server = createServer(async (req, res) => {
  const path = normalize(decodeURIComponent(new URL(req.url, "http://x").pathname));
  if (path.includes("..")) { res.writeHead(403).end(); return; }
  try {
    const body = await readFile(join(root, path));
    res.writeHead(200, { "content-type": types[extname(path)] ?? "application/octet-stream" }).end(body);
  } catch { res.writeHead(404).end(); }
});
await new Promise((r) => server.listen(0, "127.0.0.1", r));
const url = `http://127.0.0.1:${server.address().port}/test/browser/index.html`;

let failed = false;
for (const [name, engine] of [["chromium", chromium], ["firefox", firefox], ["webkit", webkit]]) {
  const browser = await engine.launch();
  try {
    const page = await browser.newPage();
    await page.goto(url);
    await page.waitForFunction(() => window.__psosfResult !== undefined, null, { timeout: 120000 });
    const result = await page.evaluate(() => window.__psosfResult);
    console.log(`${name}: ${result.passed ? "passed" : "FAILED"} (${result.count} checks)`);
    for (const f of result.failures) console.log(`  ${f.name}: ${f.problems.join("; ")}`);
    if (!result.passed) failed = true;
  } finally {
    await browser.close();
  }
}
server.close();
process.exit(failed ? 1 : 0);
