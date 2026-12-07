// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import CommonsPicture from './CommonsPicture';
import type { ReadingImage } from '../api/readings';

afterEach(cleanup);

const picture: ReadingImage = {
  url: 'https://upload.wikimedia.org/wikipedia/commons/thumb/5/55/Photosynthesis_en.svg/960px-Photosynthesis_en.svg.png',
  width: 640,
  height: 480,
  license: 'CC BY-SA 4.0',
  artist: 'At09kg, Wattcle, Nefronus',
  file: 'Photosynthesis en.svg',
  filePage: 'https://commons.wikimedia.org/wiki/File:Photosynthesis_en.svg',
};

describe('CommonsPicture', () => {
  it('loads lazily, sends no referrer and keeps its size before it loads', () => {
    render(<CommonsPicture image={picture} alt="Photosynthesis" />);
    const img = screen.getByRole('img', { name: 'Photosynthesis' });
    expect(img.getAttribute('src')).toBe(picture.url);
    expect(img.getAttribute('loading')).toBe('lazy');
    expect(img.getAttribute('referrerpolicy')).toBe('no-referrer');
    expect(img.getAttribute('width')).toBe('640');
    expect(img.getAttribute('height')).toBe('480');
  });

  it('credits the artist and license and links the file page in a new tab', () => {
    render(<CommonsPicture image={picture} alt="Photosynthesis" />);
    expect(screen.getByText(/Picture: At09kg, Wattcle, Nefronus, CC BY-SA 4\.0, from/)).toBeTruthy();
    const link = screen.getByRole('link', { name: /Wikimedia Commons/ });
    expect(link.getAttribute('href')).toBe(picture.filePage);
    expect(link.getAttribute('target')).toBe('_blank');
    expect(link.getAttribute('rel')).toContain('noopener');
    expect(link.getAttribute('rel')).toContain('noreferrer');
  });

  it('points to the file page when Commons names no artist', () => {
    render(<CommonsPicture image={{ ...picture, artist: null, license: 'Public domain' }} alt="Photosynthesis" />);
    expect(screen.getByText(/see the file page for the author, Public domain/)).toBeTruthy();
  });

  it('hides the picture and its credit if it fails to load', () => {
    const { container } = render(<CommonsPicture image={picture} alt="Photosynthesis" />);
    fireEvent.error(screen.getByRole('img'));
    expect(container.querySelector('figure')).toBeNull();
    expect(screen.queryByText(/Wikimedia Commons/)).toBeNull();
  });

  it('shows the credit as text, never as HTML', () => {
    const { container } = render(<CommonsPicture image={{ ...picture, artist: '<b>Bold</b> <a href="x">link</a>' }} alt="x" />);
    expect(container.querySelector('b')).toBeNull();
    expect(container.querySelectorAll('a').length).toBe(1);
    expect(screen.getByText(/<b>Bold<\/b>/)).toBeTruthy();
  });
});
