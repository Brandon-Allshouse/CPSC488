import { afterEach, describe, expect, it, vi } from 'vitest';
import { fetchReadings, isImageUrl, isSafeImage, type Reading, type ReadingImage } from './readings';

// Swaps in a fake fetch that answers every request with this body, and returns it so the test
// can check what was sent.
function fakeFetch(body: unknown) {
  const fetchMock = vi.fn().mockResolvedValue(new Response(JSON.stringify(body), { status: 200 }));
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

afterEach(() => {
  vi.unstubAllGlobals();
});

const reading: Reading = {
  id: 1,
  topicId: 1,
  topicName: 'Math',
  source: 'wikipedia',
  sourceName: 'Wikipedia',
  title: 'Mathematics',
  extract: 'Mathematics is a field of study.',
  url: 'https://en.wikipedia.org/?curid=18831',
  license: 'CC BY-SA 4.0',
  licenseUrl: 'https://creativecommons.org/licenses/by-sa/4.0/',
};

const paper: Reading = {
  ...reading,
  id: 2,
  source: 'arxiv',
  sourceName: 'arXiv',
  title: 'An introduction to spinors',
  url: 'https://arxiv.org/abs/1312.3824',
  license: 'CC0 1.0',
  licenseUrl: 'https://creativecommons.org/publicdomain/zero/1.0/',
};

const picture: ReadingImage = {
  url: 'https://upload.wikimedia.org/wikipedia/commons/thumb/5/55/Photosynthesis_en.svg/960px-Photosynthesis_en.svg.png',
  width: 640,
  height: 640,
  license: 'CC BY-SA 4.0',
  artist: 'At09kg',
  file: 'Photosynthesis en.svg',
  filePage: 'https://commons.wikimedia.org/wiki/File:Photosynthesis_en.svg',
};

describe('readings api', () => {
  it('asks for the topics with the seed', async () => {
    const fetchMock = fakeFetch({ readings: [reading] });
    expect(await fetchReadings([1, 2], 42)).toEqual([reading]);
    expect(fetchMock.mock.calls[0][0]).toBe('/api/readings?topics=1%2C2&seed=42');
  });

  it('drops readings whose link is not a Wikipedia article', async () => {
    fakeFetch({
      readings: [
        { ...reading, url: 'javascript:alert(1)' },
        { ...reading, url: 'https://evil.example.com/?curid=1' },
        { ...reading, url: 'https://en.wikipedia.org.evil.example.com/?curid=1' },
        { ...reading, url: 'https://en.wikipedia.org/?curid=1&x=2' },
        reading,
      ],
    });
    expect(await fetchReadings([1], 0)).toEqual([reading]);
  });

  it('checks each link against its own source', async () => {
    const book = { ...reading, id: 3, source: 'wikibooks' as const, url: 'https://en.wikibooks.org/?curid=575' };
    const lesson = { ...reading, id: 4, source: 'wikiversity' as const, url: 'https://en.wikiversity.org/?curid=2650' };
    fakeFetch({
      readings: [
        paper,
        book,
        lesson,
        { ...paper, url: 'https://arxiv.org/abs/1312.3824?x=1' },
        { ...paper, url: 'https://arxiv.org/abs/../evil' },
        // a Wikipedia link on a Wikibooks reading
        { ...book, url: 'https://en.wikipedia.org/?curid=1' },
        { ...reading, source: 'example' },
        { ...reading, licenseUrl: 'https://evil.example.com/license' },
      ],
    });
    expect(await fetchReadings([1], 0)).toEqual([paper, book, lesson]);
  });

  it('accepts OpenAlex works linked by their work id under their own license', async () => {
    const work: Reading = {
      ...reading,
      id: 5,
      source: 'openalex',
      sourceName: 'OpenAlex',
      url: 'https://openalex.org/works/W3005917828',
      license: 'CC BY',
      licenseUrl: 'https://creativecommons.org/licenses/by/4.0/',
      authors: 'Ada Lovelace',
      year: 2020,
    };
    const publicDomain = { ...work, id: 6, license: 'Public domain', licenseUrl: 'https://creativecommons.org/publicdomain/mark/1.0/' };
    fakeFetch({
      readings: [
        work,
        publicDomain,
        { ...work, url: 'https://openalex.org/works/W1?x=1' },
        { ...work, url: 'https://doi.org/10.1093/jxb/eraa075' },
        { ...work, licenseUrl: 'https://creativecommons.org/licenses/by-nc/4.0/' },
      ],
    });
    expect(await fetchReadings([1], 0)).toEqual([work, publicDomain]);
  });

  it('keeps a good picture and takes away a bad one without dropping the reading', async () => {
    const withPicture = { ...reading, image: picture };
    fakeFetch({
      readings: [
        withPicture,
        { ...reading, id: 7, image: { ...picture, url: 'https://evil.example.com/a.jpg' } },
        { ...reading, id: 8, image: null },
      ],
    });
    expect(await fetchReadings([1], 0)).toEqual([withPicture, { ...reading, id: 7, image: null }, { ...reading, id: 8, image: null }]);
  });

  it('only allows pictures on Commons upload server in the shapes the backend writes', () => {
    expect(isImageUrl(picture.url)).toBe(true);
    expect(isImageUrl('https://upload.wikimedia.org/wikipedia/commons/1/11/Chloroplast-new.jpg')).toBe(true);
    expect(isImageUrl('https://upload.wikimedia.org/wikipedia/commons/thumb/6/66/Lampyridae_%2815601446146%29.jpg/960px-Lampyridae_%2815601446146%29.jpg')).toBe(true);
    for (const bad of [
      picture.url.replace('https:', 'http:'),
      picture.url.replace('upload.wikimedia.org', 'thumb.wikimedia.org'),
      picture.url.replace('upload.wikimedia.org', 'upload.wikimedia.org.evil.example.com'),
      `${picture.url}?x=1`,
      `${picture.url}#x`,
      'https://upload.wikimedia.org/wikipedia/commons/a/ab/../../x.jpg',
      'https://upload.wikimedia.org/wikipedia/en/a/ab/Local.jpg',
      'javascript:alert(1)',
      'data:image/png;base64,AAAA',
      42,
      null,
    ]) {
      expect(isImageUrl(bad)).toBe(false);
    }
  });

  it('checks every part of a picture', () => {
    expect(isSafeImage(picture)).toBe(true);
    expect(isSafeImage({ ...picture, artist: null })).toBe(true);
    expect(isSafeImage({ ...picture, filePage: 'https://evil.example.com/wiki/File:x.jpg' })).toBe(false);
    expect(isSafeImage({ ...picture, filePage: 'javascript:alert(1)' })).toBe(false);
    expect(isSafeImage({ ...picture, width: 0 })).toBe(false);
    expect(isSafeImage({ ...picture, height: 1.5 })).toBe(false);
    expect(isSafeImage({ ...picture, license: '' })).toBe(false);
    expect(isSafeImage({ ...picture, artist: 5 })).toBe(false);
    expect(isSafeImage(null)).toBe(false);
    expect(isSafeImage('picture')).toBe(false);
  });
});
