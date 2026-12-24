import { readFileSync } from "node:fs";
import type { AddressInfo } from "node:net";

import { DEV_PASSWORD } from "../demo/hospital.ts";
import { createDemoServer } from "../demo/server.ts";
import type { Token } from "@/lib/contract";

const REPO = new URL("../../", import.meta.url);

export const readRepo = (path: string) => readFileSync(new URL(path, REPO), "utf8").replaceAll("\r\n", "\n");

const java = (module: string, path: string) =>
  readRepo(`${module}/src/main/java/tn/rnu/eniso/doserunner/${path}.java`);

/** Component names of a Java record, in order. */
export function recordFields(module: string, path: string, name = path.split("/").at(-1)!): string[] {
  const match = new RegExp(`record ${name}(?:<\\w+>)?\\(([^)]*)\\)`).exec(java(module, path));
  if (!match) throw new Error(`No record ${name} in ${module}/${path}`);
  return match[1]!.split(",").map((part) => part.trim().split(/\s+/).at(-1)!);
}

/** Constants of a Java enum, in order. */
export function enumConstants(module: string, path: string): string[] {
  const source = java(module, path).replace(/\/\*[\s\S]*?\*\/|\/\/.*/g, "");
  const match = /enum \w+ \{([^;}]*)/.exec(source);
  if (!match) throw new Error(`No enum in ${module}/${path}`);
  return match[1]!.split(",").map((s) => s.trim()).filter(Boolean);
}

export async function startDemo(options = { traffic: false }) {
  const { server, hospital } = createDemoServer(options);
  await new Promise<void>((ready) => server.listen(0, "127.0.0.1", ready));
  const base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;

  async function as(username: string) {
    const login = await fetch(`${base}/auth/login`, {
      method: "POST",
      body: JSON.stringify({ username, password: DEV_PASSWORD }),
    });
    const { accessToken } = (await login.json()) as Token;
    return async <T = Record<string, unknown>>(method: string, path: string, body?: unknown) => {
      const response = await fetch(base + path, {
        method,
        headers: { Authorization: `Bearer ${accessToken}` },
        body: body === undefined ? undefined : JSON.stringify(body),
      });
      return { status: response.status, body: (await response.json()) as T };
    };
  }
  return { as, base, hospital, stop: () => new Promise((done) => server.close(done)) };
}
