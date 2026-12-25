import { NextResponse, type NextRequest } from "next/server";

/** Sends people without a session to the login page and remembers where they were going. */
export function proxy(request: NextRequest) {
  if (request.cookies.has("DR_TOKEN")) return NextResponse.next();
  const login = new URL("/login", request.url);
  login.searchParams.set("next", request.nextUrl.pathname + request.nextUrl.search);
  return NextResponse.redirect(login);
}

export const config = { matcher: "/app/:path*" };
