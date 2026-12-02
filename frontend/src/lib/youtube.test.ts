import { describe, expect, it } from 'vitest';
import { embedUrl, thumbnailUrl, watchUrl } from './youtube';

describe('youtube urls', () => {
  it('builds the thumbnail, player and watch links for a video', () => {
    expect(thumbnailUrl('dQw4w9WgXcQ', 'mq')).toBe('https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg');
    expect(thumbnailUrl('dQw4w9WgXcQ', 'hq')).toBe('https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg');
    expect(embedUrl('dQw4w9WgXcQ')).toBe('https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ?autoplay=1&rel=0');
    expect(watchUrl('dQw4w9WgXcQ')).toBe('https://www.youtube.com/watch?v=dQw4w9WgXcQ');
  });

  it('encodes an id, so a bad one cannot change the path or add a query', () => {
    expect(thumbnailUrl('../x?y', 'mq')).toBe('https://i.ytimg.com/vi/..%2Fx%3Fy/mqdefault.jpg');
    expect(watchUrl('a&list=b')).toBe('https://www.youtube.com/watch?v=a%26list%3Db');
  });
});
