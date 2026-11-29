import { Loader2 } from 'lucide-react';

// A full-screen "Loading…", shown while the session is checked or a page's code is downloaded.
export default function PageLoading() {
  return (
    <div className="flex min-h-dvh items-center justify-center gap-2 text-sm text-muted-foreground" role="status">
      <Loader2 aria-hidden="true" className="size-4 animate-spin" />
      Loading…
    </div>
  );
}
