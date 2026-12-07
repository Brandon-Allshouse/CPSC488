import type { ReportedQuiz } from '../../api/admin';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { QUESTION_TYPE_LABELS, questionType } from '@/lib/questionTypes';
import { QuestionText } from '../QuizQuestion';
import { BanReasonForm } from './AdminParts';
import { formatDate, REPORT_REASON_LABELS } from './adminLabels';

interface Props {
  quiz: ReportedQuiz;
  /** Which reason form is open for this quiz, if any. */
  pending: 'rewrite' | 'dismiss' | null;
  /** Opens the reason form for Rewrite or Dismiss. */
  onAsk: (kind: 'rewrite' | 'dismiss') => void;
  onCancel: () => void;
  onRewrite: (reason: string) => Promise<void>;
  onDismiss: (reason: string) => Promise<void>;
}

/**
 * One reported quiz on the admin page: the report counts and what reporters said, the summary,
 * every question with its answer marked, and the Rewrite and Dismiss buttons. Written by the LLM
 * and by users, so it's plain JSX text only.
 */
export default function ReportedQuizCard({ quiz, pending, onAsk, onCancel, onRewrite, onDismiss }: Props) {
  return (
    <article aria-label={quiz.title} className="admin-quiz-report flex flex-col gap-3 rounded-lg border p-4">
      <div className="flex flex-wrap items-start justify-between gap-2">
        <div className="flex flex-col gap-1">
          <p className="font-medium">{quiz.title}</p>
          <p className="text-xs text-muted-foreground">
            {quiz.reports} {quiz.reports === 1 ? 'report' : 'reports'}, last on {formatDate(quiz.lastReportedAt)}
            {' · '}
            <span className="font-mono">{quiz.youtubeId}</span>
          </p>
          <div className="flex flex-wrap gap-1">
            {REPORT_REASON_LABELS.filter(([key]) => quiz.reasons[key] > 0).map(([key, label]) => (
              <Badge key={key} variant="outline">{`${label}: ${quiz.reasons[key]}`}</Badge>
            ))}
          </div>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          {pending === 'rewrite' ? (
            <BanReasonForm verb="rewrite" label={quiz.title} onCancel={onCancel} onConfirm={onRewrite} />
          ) : pending === 'dismiss' ? (
            <BanReasonForm verb="dismiss" label={quiz.title} onCancel={onCancel} onConfirm={onDismiss} />
          ) : (
            <>
              <Button
                size="sm"
                variant="destructive-outline"
                aria-label={`Rewrite the quiz for ${quiz.title}`}
                onClick={() => onAsk('rewrite')}
              >
                Rewrite
              </Button>
              <Button
                size="sm"
                variant="outline"
                aria-label={`Dismiss the reports on ${quiz.title}`}
                onClick={() => onAsk('dismiss')}
              >
                Dismiss
              </Button>
            </>
          )}
        </div>
      </div>
      {quiz.details.length > 0 && (
        <ul className="flex flex-col gap-1 border-l-2 pl-3 text-sm text-muted-foreground" aria-label="What reporters said">
          {quiz.details.map((detail, index) => (
            <li key={index}>{detail}</li>
          ))}
        </ul>
      )}
      <p className="text-sm leading-relaxed">{quiz.summary}</p>
      <ol className="flex flex-col gap-2 text-sm">
        {quiz.questions.map((q, qi) => (
          <li key={qi} className="flex flex-col gap-1">
            <span className="font-medium">
              {`${qi + 1}. `}
              {/* the blank shows the answer filled in, so the admin reads the sentence as it's meant */}
              <QuestionText type={questionType(q)} question={q.question} chosen={q.options[q.answerIndex]} answer={q.options[q.answerIndex]} />{' '}
              <Badge variant="secondary" className="align-middle">{QUESTION_TYPE_LABELS[questionType(q)]}</Badge>
            </span>
            <ul className="grid gap-x-4 gap-y-0.5 pl-4 sm:grid-cols-2">
              {q.options.map((option, oi) => (
                <li key={oi} className={oi === q.answerIndex ? 'font-medium text-success' : 'text-muted-foreground'}>
                  {option}
                  {oi === q.answerIndex && ' (answer)'}
                </li>
              ))}
            </ul>
            <span className="pl-4 text-xs text-muted-foreground">{q.explanation}</span>
          </li>
        ))}
      </ol>
      <p className="text-xs text-muted-foreground">
        {`${quiz.questions.length} ${quiz.questions.length === 1 ? 'question' : 'questions'}. `}
        {`Written ${formatDate(quiz.writtenAt)} from the video's ${quiz.source === 'transcript' ? 'captions' : 'title and description'}.`}
      </p>
    </article>
  );
}
