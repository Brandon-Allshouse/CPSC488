/**
 * Makes the browser save `blob` as `fileName`, through a temporary object URL and a hidden link.
 * The URL is freed right after, even if the click throws, so repeated downloads don't leak memory.
 */
export function saveFile(blob: Blob, fileName: string): void {
  const url = URL.createObjectURL(blob);
  try {
    const link = document.createElement('a');
    link.href = url;
    link.download = fileName;
    document.body.appendChild(link);
    try {
      link.click();
    } finally {
      link.remove();
    }
  } finally {
    // Freed on the next tick: some browsers haven't started reading the blob when click() returns.
    setTimeout(() => URL.revokeObjectURL(url), 0);
  }
}
