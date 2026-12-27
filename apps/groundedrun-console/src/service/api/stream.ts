/** Read the named JSON frames produced by our Spring SSE endpoints. */
export async function readEvents<T>(response: Response, receive: (event: T) => void, interrupted: string) {
  if (!response.body) throw new Error(interrupted);
  const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
  let buffer = '';
  let finished = false;
  try {
    while (!finished) {
      // eslint-disable-next-line no-await-in-loop -- Each SSE frame may continue the previous read.
      const { done, value } = await reader.read();
      if (done) break;
      buffer += value;
      const frames = buffer.split(/\r?\n\r?\n/);
      buffer = frames.pop() || '';
      for (const frame of frames) {
        const lines = frame.split(/\r?\n/);
        const type = lines
          .find(line => line.startsWith('event:'))
          ?.slice(6)
          .trim();
        if (type) {
          const payload = lines
            .filter(line => line.startsWith('data:'))
            .map(line => line.slice(5))
            .join('\n');
          receive({ type, data: JSON.parse(payload) } as T);
          finished = type === 'done' || type === 'failed';
        }
        if (finished) break;
      }
    }
    if (!finished) throw new Error(interrupted);
  } finally {
    reader.releaseLock();
  }
}
