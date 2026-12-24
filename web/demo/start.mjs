/** `npm run demo`: the app on http://localhost:3000 with an in-memory hospital behind it. No Docker needed. */
import { spawn } from "node:child_process";

import { DEV_PASSWORD } from "./hospital.ts";
import { createDemoServer } from "./server.ts";

const { server } = createDemoServer({ traffic: true });
server.listen(0, "127.0.0.1", () => {
  // This computer only: the demo logs anyone in with one click.
  const next = spawn(process.execPath, ["node_modules/next/dist/bin/next", "dev", "-H", "127.0.0.1", ...process.argv.slice(2)], {
    stdio: "inherit",
    env: {
      ...process.env,
      DOSERUNNER_GATEWAY_URL: `http://127.0.0.1:${server.address().port}`,
      DOSERUNNER_DEV_PASSWORD: DEV_PASSWORD,
      DOSERUNNER_DEMO: "1",
    },
  });
  next.on("exit", (code) => process.exit(code ?? 0));
  for (const signal of ["SIGINT", "SIGTERM"]) process.on(signal, () => next.kill(signal));
});
