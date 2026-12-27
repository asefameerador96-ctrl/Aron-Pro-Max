"use client";
import { useEffect, useRef, useState } from "react";

type State = "queued" | "running" | "done" | "failed";
const POLL_MS = 4000;

/** A report made as an export job: waits for it, then downloads the file by itself, as the current portal does. The link stays for a second download. */
export function ExportWait({ initial, href, text }: { initial: State; href: string; text: { queued: string; ready: string; failed: string } }) {
  const [state, setState] = useState<State>(initial);
  const link = useRef<HTMLAnchorElement>(null);
  const started = useRef(false);
  const waiting = state === "queued" || state === "running";

  useEffect(() => {
    if (!waiting) return;
    const timer = setInterval(async () => {
      const r = await fetch(`${href}&state=1`, { cache: "no-store" }).catch(() => null);
      if (!r?.ok) return; // a lost connection: the next round asks again
      const next = ((await r.json().catch(() => null)) as { status?: State } | null)?.status;
      if (next) setState(next);
    }, POLL_MS);
    return () => clearInterval(timer);
  }, [waiting, href]);

  useEffect(() => {
    if (state !== "done" || started.current) return;
    started.current = true;
    link.current?.click();
    // Without the job in the address, a reload of the page does not download the file a second time.
    const url = new URL(window.location.href);
    url.searchParams.delete("job");
    window.history.replaceState(null, "", url);
  }, [state]);

  return (
    <p role={state === "failed" ? "alert" : "status"} className={`rounded p-3 text-sm ${state === "failed" ? "bg-red-50 text-red-900" : "bg-sky-50 text-sky-900"}`} data-testid="export-job" data-state={state}>
      {state === "done" ? <a ref={link} className="font-semibold underline" href={href} download="">{text.ready}</a> : state === "failed" ? text.failed : text.queued}
    </p>
  );
}
