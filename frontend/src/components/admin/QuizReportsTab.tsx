import { useState } from 'react';
import { Flag } from 'lucide-react';
import type { ReportedQuiz } from '../../api/admin';
import { AdminSection, emptyText, FilterChips, ResultCount, selectClassName, Toolbar, type TabState } from './AdminParts';
import { REPORT_REASON_LABELS } from './adminLabels';
import ReportedQuizCard from './ReportedQuizCard';

interface Props extends TabState {
  quizzes: ReportedQuiz[];
  onRewrite: (quiz: ReportedQuiz, reason: string) => Promise<void>;
  onDismiss: (quiz: ReportedQuiz, reason: string) => Promise<void>;
}

type Reason = 'all' | keyof ReportedQuiz['reasons'];
type Sort = 'most' | 'newest';

const REASON_FILTERS: [Reason, string][] = [['all', 'All'], ...REPORT_REASON_LABELS];

/**
 * The Reported quizzes tab: each reported summary and quiz as a card, filtered by what reporters
 * said was wrong and sorted by report count or newest report. The cards scroll in their own box.
 */
export default function QuizReportsTab({ quizzes, onRewrite, onDismiss, loaded, pending, onPending }: Props) {
  const [reason, setReason] = useState<Reason>('all');
  const [sort, setSort] = useState<Sort>('most');

  // The server sends them most reported first; "newest" sorts by the latest report instead.
  const kept = reason === 'all' ? quizzes : quizzes.filter((quiz) => quiz.reasons[reason] > 0);
  const shown = sort === 'most' ? kept : [...kept].sort((a, b) => b.lastReportedAt.localeCompare(a.lastReportedAt));

  return (
    <AdminSection
      id="admin-quiz-reports"
      title="Reported quizzes"
      icon={<Flag />}
      description="Summaries and quizzes users said are wrong. Rewrite deletes it so the AI writes a new one the next time the video is opened; points already earned stay. Dismiss keeps it and clears the reports."
    >
      <Toolbar>
        <FilterChips label="Report reason" options={REASON_FILTERS} value={reason} onChange={setReason} />
        <select aria-label="Sort reported quizzes" className={`${selectClassName} sm:ml-auto`} value={sort} onChange={(e) => setSort(e.target.value as Sort)}>
          <option value="most">Most reported</option>
          <option value="newest">Newest report</option>
        </select>
      </Toolbar>
      <ResultCount loaded={loaded} shown={shown.length} total={quizzes.length} />
      <div className="admin-quiz-list flex max-h-[40rem] flex-col gap-3 overflow-y-auto pr-1">
        {shown.length === 0 && (
          <p className="py-4 text-center text-sm text-muted-foreground">
            {emptyText(loaded, quizzes.length === 0 ? 'No reported quizzes.' : 'No reported quizzes for this reason.')}
          </p>
        )}
        {shown.map((quiz) => (
          <ReportedQuizCard
            key={quiz.youtubeId}
            quiz={quiz}
            pending={pending === `rewrite:${quiz.youtubeId}` ? 'rewrite' : pending === `dismiss:${quiz.youtubeId}` ? 'dismiss' : null}
            onAsk={(kind) => onPending(`${kind}:${quiz.youtubeId}`)}
            onCancel={() => onPending(null)}
            onRewrite={(why) => onRewrite(quiz, why)}
            onDismiss={(why) => onDismiss(quiz, why)}
          />
        ))}
      </div>
    </AdminSection>
  );
}
