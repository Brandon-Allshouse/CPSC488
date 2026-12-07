// @vitest-environment jsdom
import { describe, expect, it, vi } from 'vitest';
import { notifyLearningAction, onLearningAction } from './learningActions';

describe('learningActions', () => {
  it('calls every listener once per action until it stops listening', () => {
    const first = vi.fn();
    const second = vi.fn();
    const stopFirst = onLearningAction(first);
    const stopSecond = onLearningAction(second);

    notifyLearningAction();
    expect(first).toHaveBeenCalledTimes(1);
    expect(second).toHaveBeenCalledTimes(1);

    stopFirst();
    notifyLearningAction();
    expect(first).toHaveBeenCalledTimes(1);
    expect(second).toHaveBeenCalledTimes(2);
    stopSecond();
  });

  it('does nothing when nobody is listening', () => {
    expect(() => notifyLearningAction()).not.toThrow();
  });
});
