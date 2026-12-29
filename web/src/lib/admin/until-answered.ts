/** Sends an idempotent request again while the server answers "busy" (503): at most `tries` times in all, `waitMs` apart. Any other answer is final. */
export async function untilAnswered<R extends { ok: boolean; problem?: { code?: string } }>(send: () => Promise<R>, tries = 12, waitMs = 4000): Promise<R> {
  let r = await send();
  for (let i = 1; i < tries && !r.ok && r.problem?.code === "ERR_SERVICE_UNAVAILABLE"; i++) {
    await new Promise((done) => setTimeout(done, waitMs));
    r = await send();
  }
  return r;
}
