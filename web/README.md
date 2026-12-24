# DoseRunner web

The web app for DoseRunner, built with Next.js in the visual style of [Linear](https://linear.app).

| Role | Pages |
|---|---|
| Nurse | Orders: place an order, follow it, confirm the delivery |
| Pharmacist | Pharmacy queue, Orders, Formulary, and Fleet |
| Fleet operator | Fleet, with running missions and dead letters |
| Auditor | Custody audit, and the order behind each record |
| Admin | Members: accounts and roles |

## Try it without Docker

You need Node 22.18 or later. In `web/`, run:

```bash
npm install
npm run demo
```

Open http://localhost:3000 and choose one of the five demo accounts.

The demo answers from memory. It has the seeded wards, robots, and drugs, and colleagues who keep placing and handling orders. A restart resets it.

## Run it against the services

1. Start the stack. The [root README](../README.md#run-the-local-stack) has the commands.
2. In `web/`, run `npm install`, then `npm run dev`.
3. Open http://localhost:3000 and log in as one of the [dev users](../README.md#dev-users-seeded-by-identity-service-flyway-v2-dev-only).

The default addresses match `deploy/compose/docker-compose.yml`. To change them, copy `.env.example` to `.env.local`.

| Variable | Default | Use |
|---|---|---|
| `IDENTITY_URL` | `http://localhost:8081` | identity-service |
| `ORDER_URL` | `http://localhost:8082` | order-service |
| `DISPATCH_URL` | `http://localhost:8083` | dispatch-service |
| `CUSTODY_URL` | `http://localhost:8084` | custody-service |
| `DOSERUNNER_GATEWAY_URL` | none | One address for all four services, such as the Istio ingress. It replaces the four above. |
| `DOSERUNNER_DEV_PASSWORD` | none | Shows a one-click login for each dev user. Never set it where real people log in. |

For a production build, run `npm run build`, then `npm start`.

## Keyboard shortcuts

| Keys | Action |
|---|---|
| `Ctrl` `K` | Open the command menu, or paste an order ID into it |
| `C` | New order |
| `G` then `P`, `O`, `D`, `F`, `A`, or `M` | Go to Pharmacy queue, Orders, Formulary, Fleet, Custody audit, or Members |
| `J` and `K`, or the arrow keys | Move through a list |
| `Enter` | Open the selected order |
| `V` and `R` | Validate or reject the selected order in the pharmacy queue |
| `Ctrl` `Enter` | Send the open form |
| `Esc` | Close a dialog or menu |

On a Mac, `Cmd` works too.

## Where things are

| Folder | Content |
|---|---|
| `src/app` | Pages, and the two API routes that talk to the services |
| `src/features` | One folder per page: orders, pharmacy, formulary, fleet, audit, and members |
| `src/components` | The shell, the icons, and the shared controls |
| `src/lib` | Rules and data. `access.ts` says who opens what, `orders.ts` holds the order rules, and `queries.ts` loads and changes data. |
| `demo` | The in-memory hospital behind `npm run demo` |
| `tests` | Rules, a full delivery against the demo, and the contract checks |

Colours, type sizes, and animations are defined once, in `src/app/globals.css`.

**Login.** `/api/session` trades the username and password for a token and keeps it in an HttpOnly cookie. `/api/[...path]` adds the token to each call and forwards the call to the service that owns the path. The page's JavaScript never sees the token. The app hides what a role cannot do, and the services still decide.

**Contracts.** `src/lib/contract.ts` mirrors the Java records and enums. `src/lib/hospital.ts` mirrors the wards and the floor map, which no service offers over REST. `npm test` compares both with the Java sources, the seed SQL, and `floor.txt`, so a backend change that the app does not know about fails a test.

## What the app leaves out

The app only offers what the services can do today.

- dispatch-service has no route yet to abort a mission, show the active strategy, or open one robot or one mission.
- order-service has no route to close a manual delivery, so such an order stays under **Manual delivery**.
- order-service accepts the same order twice. When no answer comes back after **Place order**, the app asks the nurse to check the list first.

## Check a change

```bash
npm run typecheck
npm run lint
npm test
npm run build
```
