// @vitest-environment jsdom
import { cleanup, render, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { ReportedQuiz } from '../../api/admin';
import ReportedQuizCard from './ReportedQuizCard';

afterEach(cleanup);

const fiveQuestions: ReportedQuiz = {
  youtubeId: 'video000001',
  title: 'How Plants Grow',
  reports: 1,
  lastReportedAt: '2026-11-30T00:00:00Z',
  reasons: { wrongAnswer: 1, confusing: 0, notAboutVideo: 0, other: 0 },
  details: [],
  summary: 'Plants make food from light.',
  questions: ['One', 'Two', 'Three', 'Four', 'Five'].map((n, i) => ({
    question: `Question ${n}?`,
    options: [`${n} a`, `${n} b`, `${n} c`, `${n} d`],
    answerIndex: i % 4,
    explanation: `Because ${n}.`,
  })),
  source: 'transcript',
  writtenAt: '2026-11-20T00:00:00Z',
};

describe('ReportedQuizCard', () => {
  it('lists all 5 questions of a quiz with each answer marked', () => {
    render(<ReportedQuizCard quiz={fiveQuestions} pending={null} onAsk={vi.fn()} onCancel={vi.fn()} onRewrite={vi.fn()} onDismiss={vi.fn()} />);
    const card = screen.getByRole('article', { name: 'How Plants Grow' });
    expect(within(card).getByText('Question Five?')).toBeTruthy();
    // saved without a type: shown as multiple choice
    expect(within(card).getAllByText('Multiple choice')).toHaveLength(5);
    // the fifth question's answer is its first option (index 4 % 4)
    expect(within(card).getByText('Five a (answer)')).toBeTruthy();
    expect(within(card).getAllByText(/\(answer\)/)).toHaveLength(5);
    expect(within(card).getByText(/^5 questions\./)).toBeTruthy();
  });

  it('shows true/false and fill-in-the-blank questions with their kind and the blank filled in', () => {
    const quiz: ReportedQuiz = {
      ...fiveQuestions,
      questions: [
        { type: 'true_false', question: 'Plants eat sand.', options: ['True', 'False'], answerIndex: 1, explanation: 'They use light.' },
        { type: 'fill_blank', question: 'Plants make sugar by ____.', options: ['photosynthesis', 'osmosis', 'erosion', 'digestion'], answerIndex: 0, explanation: 'Light to sugar.' },
      ],
    };
    render(<ReportedQuizCard quiz={quiz} pending={null} onAsk={vi.fn()} onCancel={vi.fn()} onRewrite={vi.fn()} onDismiss={vi.fn()} />);
    expect(screen.getByText('True or false')).toBeTruthy();
    expect(screen.getByText('False (answer)')).toBeTruthy();
    expect(screen.getByText('Fill in the blank')).toBeTruthy();
    const blank = document.querySelector('.quiz-blank');
    expect(blank?.textContent).toBe('photosynthesis');
    expect(screen.getByText('photosynthesis (answer)')).toBeTruthy();
  });

  it('says "question" for an older one-question quiz', () => {
    render(<ReportedQuizCard quiz={{ ...fiveQuestions, questions: fiveQuestions.questions.slice(0, 1) }} pending={null}
      onAsk={vi.fn()} onCancel={vi.fn()} onRewrite={vi.fn()} onDismiss={vi.fn()} />);
    expect(screen.getByText(/^1 question\./)).toBeTruthy();
  });
});
