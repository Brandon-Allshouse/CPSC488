# Frontend

How the React app looks and behaves, and how to extend it. The folder layout and how pages are
chosen are in [architecture.md](architecture.md#frontend).

## Feed slide layout

Every feed card (`VideoCard.tsx`, `ReadingCard.tsx`) is exactly as tall as the feed list
(`h-full`), because `FeedPage` moves one card per scroll step of that height. So nothing in a card
may grow it. A video card keeps the video fully visible and lets the details scroll instead:

- **Below xl (1280px), video on top:** the frame is `aspect-video shrink-0`, so the quiz can never
  squeeze it. Its width is capped at `(100dvh - 26rem) * 16/9` so its height leaves at least 18rem
  for the details (the other 8rem is the 81px header, the card's 2rem padding and 1rem gap), but
  never under `min-w-64` (256 x 144). The details panel is `min-h-0 max-h-full`, and its summary
  and quiz sit in `.video-panel-scroll` (`min-h-0 flex-1 overflow-y-auto overscroll-contain`); the
  title, thumbs and save menu stay above it, so the save menu's popup isn't clipped.
- **From xl, side by side:** the card goes up to `max-w-7xl` (with `pr-16` so the feed's up/down
  buttons on the right never cover it), the details are a fixed `w-96` column
  beside the video (`max-h-full`, scrolling inside the same way), and the video fills the rest,
  capped at `(100dvh - 10rem) * 16/9` so it's never taller than the card.
- **Scrolling:** `overscroll-contain` stops a swipe that reaches the end of the details from also
  moving the feed. ↓/↑ (and J/K, and the side buttons) scroll `.video-panel-scroll` first when it
  has more to show, then move to the next card, the same as a long Quick read's `.reading-scroll`.

Pixel budgets (header 81px, card padding 32px, gap 16px):

| Screen | Feed width (sidebar from 1024px) | Video | Room for the details |
|---|---|---|---|
| Phone 390 x 844 | 390 | 358 x 201 | ~500px, under the video |
| Tablet 1024 x 768 | 768 | 626 x 352 (height cap) | 288px, scrolls inside |
| 1280 x 720 | 1024 | 536 x 302, beside | 384 x up to 607px |
| 1366 x 768 | 1110 | 622 x 350, beside | 384 x up to 655px |
| 1920 x 1080 | 1664 (card max 1280) | 792 x 446, beside | 384 x up to 967px |

Checked on 2026-12-05 with Playwright (Chromium, light and dark themes) on a page with the real
header height, sidebar and `VideoCard`, a 5-question quiz with a long summary and long questions,
and the first question answered: the video and the details panel were fully inside the card at
390 x 844, 800 x 600, 1024 x 768, 1280 x 720, 1366 x 768 and 1920 x 1080, with the sizes in the
table. The summary, question, explanation and Next took 725px; that fits whole at 1920 x 1080 and
scrolls inside the panel elsewhere (441px visible at 1280 x 720, 328px on the phone). Focus moving
to Next after an answer scrolls it into view inside the panel.

## Styling

The UI is built from [shadcn/ui](https://ui.shadcn.com) components styled with
[Tailwind CSS](https://tailwindcss.com). shadcn/ui isn't a library you install: its components are
short source files you copy into `src/components/ui/` and own. Colors come from the variables at the
top of `src/styles/index.css` (`background`, `card`, `primary`, `muted`, `destructive`, ...), so changing a
color there changes it everywhere. Icons come from [lucide-react](https://lucide.dev).

### Colors and contrast

Both themes are built in layers, so the page, the frames around it and the cards on it never blend
together (the first version had white cards on a near-white page, and one flat dark slab in dark mode):

| Token | Used for | Light | Dark |
| --- | --- | --- | --- |
| `background` | the page | cool blue-gray `oklch(0.94 0.014 260)` | deep `oklch(0.18 0.02 265)` |
| `card` / `popover` | cards, menus, inputs, outline buttons | white | lifted `oklch(0.26 …)` / `oklch(0.29 …)` |
| `header` / `sidebar` | the top bar / the feed's side columns | white / `oklch(0.97 …)` | `oklch(0.23 …)` / `oklch(0.21 …)` |
| `muted` | panels inside a card, table headers, row hover | same as the page | a step above cards |
| `primary` | buttons, links, the active tab's underline, focus rings | blue `oklch(0.5 0.2 262)` | `oklch(0.74 0.15 262)` |
| `primary-soft` | what's selected or active: picked topic chips, the current sidebar item and tab, liked/saved buttons, your leaderboard row, stat icons, the Study box, the Quick read label | pale blue | dark blue |
| `success-soft` / `destructive-soft` | right / wrong quiz answers, success and error alerts and badges, the pressed dislike button | pale green / red | dark green / red |
| `border` / `input` | card and divider lines / the outline of text fields and selects | `oklch(0.84 …)` / `oklch(0.62 …)` | `oklch(0.42 …)` / `oklch(0.6 …)` |

Rules to keep when changing a color or a component:

- Use the tokens (`bg-primary-soft`, `bg-success-soft`, `text-muted-foreground`, ...), not fixed
  colors (`bg-white`, `text-gray-500`, `text-emerald-600`) or opacity tricks (`bg-primary/10`,
  `text-muted-foreground/80`, `opacity-60` on text). Fixed colors ignore dark mode, and opacity
  lowers contrast by an amount nobody checks. The video frame (`bg-black`) and the shade over a
  thumbnail are the only exceptions.
- Selected things get more than a color change: the `primary-soft` fill, `primary` text and a
  `primary` border or underline, plus `aria-pressed`/`aria-selected`/`aria-current`.
- WCAG 2.2 AA: text at least 4.5:1 against the surface it's on; field outlines, focus rings and
  the outlines that show a selected or answered option at least 3:1 (SC 1.4.11). Focus rings stay
  on (`:focus-visible` in `index.css`, `focus-visible:ring-*` in the components).

`src/styles/contrast.test.ts` enforces this. It reads `index.css`, converts every `oklch()` token of
`:root` and `.dark` to sRGB (`src/lib/contrast.ts`, itself tested on known colors) and checks each
text/surface pair the app uses for 4.5:1, inputs and rings for 3:1, that cards stand apart from the
page (at least 1.15:1 and 0.06 lightness), that borders, the header, sidebar, muted panels and soft
fills differ from cards, and that both themes define the same tokens. A color change that breaks
any of these fails `npm test`. A new token needs a line in `@theme inline`
(`--color-name: var(--name);`) to work as a Tailwind class, and a pair in the test if text sits on it.

## Getting around

- **The BrainFeed logo and name** (top left, on every signed-in page) go back to the feed. On the
  feed itself they scroll back to the first video.
- **A title on "Your videos" or "Watch history"** (both in the Profile menu) opens that video in the feed. If it's
  already loaded, the feed scrolls to it; if not, it's added at the top. Either way it's outlined
  for a few seconds, and scrolling carries on from there. A video is never shown twice.
- **The bookmark button** on a video (signed-in users only) opens "Save to": tick the Study
  notebook or a playlist to save the video there, untick to remove it, or type a name to make a new
  playlist with the video in it (`SaveMenu.tsx`). Playlists are managed on the Saved tab of "Your
  videos".
- **The feed's side columns** show on wide screens only. The left one has the same links as the
  Profile menu plus the topics the feed is built from (or "Couldn't load your topics." if
  `/api/topics` failed). The right one ("Up next", 1280px and wider)
  lists the next five videos (click one to jump to it). ↓/J and ↑/K still move through the feed.
- **Your progress** (left column, signed-in users): videos watched today, saved videos and liked
  videos. "Today" comes from the watch history, which only keeps 25 videos, so it shows "25+" when
  the history is full, and it follows removals and "Clear history" on the Watch history page. Built
  in `lib/activity.ts`; there's no stats endpoint yet.
- **Daily goal** (top of Your progress, `DailyGoalProgress.tsx`): a ring with "4 of 5 today", then
  "Daily goal met. Nice work." once it's reached, the streak ("6-day streak"), the streak freezes
  held and when the next one comes, "Freeze used on Dec 5" after a freeze was spent, "Days end at
  midnight UTC." and a "Change goal" link to the Account page. The numbers all come from
  `GET /api/me/goal`; the ring never counts anything itself. It loads again whenever an answer,
  Review retry, checkpoint answer or flashcard review goes through, or a Quick check answer that
  counted (`countsTowardGoal`): those API functions call
  `notifyLearningAction()` (`lib/learningActions.ts`), a window event the ring listens for. Guests
  don't get it; their sign-in box says logging in lets them set a daily goal.
- **Thumbs up / down** on each video. A dislike shows "Got it. This video won't come back in your
  feed, and you'll see less from (channel)." The card stays put so the dislike can be undone, and
  the next pages leave it out. Guests can vote too: their newest 50 likes and 50 dislikes are kept
  in this browser (`lib/guestVotes.ts`, checked when read since storage can be edited) and sent
  with each feed request. Signed-in users' votes are saved on the server, and signing in deletes
  the browser's guest votes. After any vote the feed asks for page 0 again (same seed, skipping
  videos already shown), since the vote reorders what comes next. The order itself (fresh first,
  no channel twice in a row) is all the backend's; see "Fresh first" and "Variety" in api.md.
- **Quick reads:** after every 5 videos the feed shows a card with a short read about a picked
  topic (`ReadingCard.tsx`): the opening of its Wikipedia article, a Wikibooks or Wikiversity page,
  an arXiv abstract or an OpenAlex research work's abstract. `feedItems.mixSources` deals them out source by source so two cards in a
  row aren't from the same site. Cards are as tall as a video so scrolling and ↓/J work the
  same (on a short screen, ↓/↑ first scroll through a reading's text, then move on). If readings
  load after you've scrolled past one's spot, the feed keeps the card you're on in place. Each reading shows once, in the feed seed's order; when they run out it's just videos. The
  card says "Quick read from Wikibooks" (or its source), and its footer gives the credit its
  license asks for: "From Wikibooks, shortened. Text available under CC BY-SA 4.0", or for arXiv
  "Paper abstract from arXiv, shortened. Shared under CC0 1.0" plus arXiv's requested thanks, or
  for OpenAlex "Abstract by <authors> (<year>), shortened. Shared under CC BY. Found through
  OpenAlex.", with the license linked; the link says "Read the full article", "Read it in the
  book", "Read the full lesson", "Read the paper" or "See the work" (new tab, `noopener noreferrer`).
  A wiki reading with a free lead picture shows it under the title (`CommonsPicture.tsx`): a
  fixed-height box with the picture fitted inside (`object-contain`, explicit `width`/`height`, so
  nothing jumps), `alt` is the reading's title, `loading="lazy"`, `decoding="async"` and
  `referrerPolicy="no-referrer"`, and a caption "Picture: <artist>, <license>, from Wikimedia
  Commons" linking the file's Commons page. If the picture fails to load, the picture and its
  caption are hidden together and the text stays. The Flashcards card shows the same picture,
  smaller, above the flip card, when the card's reading has one. The card's element id and React key
  use the reading's own `id`, since a topic can have one card per source. The text is untrusted
  and shown as plain React text, and `api/readings.ts` drops any reading whose link doesn't match
  its own source's pattern (`https://en.wikipedia.org/?curid=<n>`, the same for Wikibooks and
  Wikiversity, `https://arxiv.org/abs/<id>`, `https://openalex.org/works/W<n>`) or whose license
  link isn't one of the four Creative Commons pages the backend links. A picture is checked too
  (`isSafeImage`: an `upload.wikimedia.org/wikipedia/commons/...` address in the backend's shape,
  a `commons.wikimedia.org/wiki/File:` page link, sizes 1-4000); a bad one is taken off and the
  reading kept. The production CSP's `img-src` allows `https://upload.wikimedia.org` for these.
  If readings can't be loaded the feed is just videos, with no error. Up next still counts videos
  only (`lib/feedItems.ts` maps between card and video positions).
- **Explore more subjects** (under "Up next"): up to four subjects the feed isn't built from yet.
  "Add" saves it to your interests (in the browser only for guests) and the feed starts over with
  it mixed in. Which four you see changes each visit (`suggestSubjects` in `FeedPage.tsx`).
- **Video Summary** (under each video): pressing play, or "Summarize and quiz me", asks for the
  video's summary and quiz (5 questions, or 3-4 when the model's others failed the checks; an older
  2-question quiz gets 3 more the next time it's opened). The quiz is a stepper, one question at a
  time so it fits under the video: "Question 2 of 5" (the fieldset's legend), the options (see
  "Question types" below), and once answered the verdict, the explanation and "Next question" (only enabled once the question
  is answered; focus moves to it after the verdict, so keyboard users press Enter to go on). "Back"
  shows earlier questions with their results, and they can't be answered twice. Above it,
  "Answered 2 of 5 · 1 right" (`aria-live="polite"`) and one segment per question, green right, red
  wrong, ringed for the one showing. After the last one, "See your score" opens the score screen:
  "4/5" large, "You got 4 of 5 right. +40 points.", "Review answers" (steps through them again from
  question 1), "Retake" and "See the leaderboard". Moving between questions moves focus to the new
  question's legend (or the score), never on first load; the fade between them is off with
  reduced motion. The first time anyone asks for a video it takes 10-60
  seconds while the model writes it; after that it's saved and shows up instantly for everyone.
  Picking an answer sends it to the backend, which says whether it's right and why. Signed-in users
  see "+10 points" for a right first answer and their streak; guests see "Log in to earn points".
  "Retake" clears the answers (retakes are checked but never score again), and "See the
  leaderboard" opens the leaderboard. While a summary is being written the box asks every 2
  seconds, every 5 after the first 30, and stops after 3 minutes or when the card goes away; a
  rate limit shows the backend's message with "Try again". A small "Report" link under it opens a
  short form (what's wrong, plus optional words up to 200 characters) for when the summary or quiz
  is wrong; it says "Thanks for the report" (or that your earlier report was updated), and asks
  guests to log in. Focus moves to the first reason when it opens, back to "Report" on Cancel or
  Escape, and to the thanks line after sending. Built in `StudyBox.tsx` and `ReportQuiz.tsx`.
- **Question types** (`QuizQuestion.tsx`, `lib/questionTypes.ts`): a quiz mixes multiple choice
  (4 options in a grid), true/false (a statement and two big "True" / "False" buttons side by
  side) and fill in the blank (the sentence with an underlined blank, and a word bank of 4 chips).
  After answering, the blank fills with the picked word: green when right, or crossed out in red
  with the right word beside it (screen readers hear "You picked X; the answer is Y"; an empty
  blank is read as "blank"). The video quiz, checkpoints, Review cards and the Review tab all use
  `QuestionText` and `AnswerOptions`, so every kind looks and works the same everywhere; a question
  with no `type` (older quizzes) is multiple choice. The buttons are real buttons in a labelled
  group ("Options", "True or false", "Word bank") with `aria-pressed`, so Tab, Enter and Space work
  and the feed's letter shortcuts are untouched. The admin's reported-quiz list shows each
  question's kind and fills the blank with the answer.
- **Your videos → Review** (signed in only): your missed quiz questions by topic. "Due now (N)"
  (where it opens when anything is due) shows the ones the feed's Review cards would ask now, and
  "All (N)" every one still on the list; a not-due one there says when it comes back ("Comes back
  in a few minutes", "tomorrow", "in 3 days") and can still be retried. Whether a question is due
  comes from the backend (`dueAt`, `due`), never the browser's clock. Pick an option
  to retry, read the explanation, and press Next after a right answer to move on. A wrong retry
  stays on the list and unlocks again next time the tab loads, so you can't just click the answer
  you were shown. A wrong retry also says when the question comes back in the feed ("tomorrow",
  "in 3 days"), since it shares the feed's schedule. Click a video title to watch it in the feed.
  Built in `MissedQuestionsPanel.tsx`.
- **Review cards** (`ReviewFeedCard.tsx`, signed in only): after the 6th video of every 10 (6, 16,
  26..., never next to a Quick read or Flashcards card), one missed quiz question that's due, with
  the video's thumbnail and title (click to watch it in the feed), the options and "Your first
  answer" on the wrong pick. Answering uses the same retry as the Review tab: right shows
  "Cleared." with the explanation, wrong shows the right answer, the explanation and when it comes
  back. One answer per card (a double click sends one request); a 404 says it was already cleared,
  a 401 asks to log in again, and other errors show the backend's message and can be tried again.
  `hooks/useFeedReview.ts` asks `GET /api/me/review/due` each time the loaded videos reach a new
  spot (so questions that came due while scrolling show up), skips questions already given a spot,
  and never changes a spot once decided, so the same question never shows twice in one visit.
  Guests never ask; a spot with nothing due, or a failed request, just has no card.
  `lib/reviewCards.ts` places them (`insertReviewCards`), separate from `lib/feedItems.ts`.
- **Flashcards cards** (`FlashcardFeedCard.tsx`): after the 3rd video of every 5 (3, 8, 13...,
  so never next to a Quick read, which comes after the 5th), a card with 4 flashcards about the
  picked topics, one at a time with Previous/Next and "Card 2 of 4". They come from
  `GET /api/flashcards` in the feed seed's order (`hooks/useFeedFlashcards.ts`, one page of 40 at a
  time, the next only once the feed has loaded enough videos to need it), split into groups of 4 by
  `groupFlashcards` and placed by `interleaveFeed` in `lib/feedItems.ts`; a short last group of
  one or two is left out. With no cards ready for the picked topics there are simply no Flashcards
  cards, and a failed request leaves the feed as it was, with no error. Each card shows its topic
  and credits the Quick read it was written from (title linked to the page on the source's site,
  the source's name and its license, like a Quick read), and says it was written by AI. The card
  (`FlipCard.tsx`) is a real button, so a click, Space or Enter flips it; its label names the side
  showing, and a polite live region reads the back after a flip. With "reduce motion" on
  (`prefersReducedMotion` in `lib/motion.ts`) the side just changes instead of the 3D turn.
  Once a card is flipped, signed-in users mark it "Got it" or "Still learning" right on the feed
  card: a card not in My flashcards yet is added (`addToDeck`, due right away) and then reviewed
  (`reviewCard`), so marking it is its first Leitner review and there's no separate add button. The
  note under it says the new box and date; the card then shows "In My flashcards". A card already
  in the deck that isn't due yet (409) just says it comes back there when due. Before the flip the
  card says "Think of the answer, then flip the card."; guests see "Log in to keep track of the
  cards you know." A full deck or a rate limit shows the backend's message. `api/flashcards.ts` drops a card whose link or license isn't one the backend builds
  (the same check as Quick reads), and takes off a picture that fails `isSafeImage`. A card whose
  reading has a picture shows it small above the flip card, with its credit (`CommonsPicture`).
  Videos and Quick reads no longer carry flashcards of their own.
- **Quick check cards** (`QuickCheckFeedCard.tsx`): after the 7th video of every 10 (7, 17,
  27...; Flashcards take the 3rd and 8th, Quick reads the 5th and 10th, Review the 6th and
  Checkpoints the 9th, so this spot has a video on each side), one multiple-choice question about a
  picked topic, written by AI from a Quick read. Guests get them too. The card shows "Quick check",
  the topic, "From Wikibooks: (title). Practice only, no points.", the question and 4 option
  buttons (Tab, then Enter or Space, answers). The answer goes to the server, which only then says
  which option was right: the right one turns green with a check, a wrong pick red, and "Right." or
  "Not quite." comes with the explanation in a polite status line (plus "Counted toward your daily
  goal." for a signed-in user's right first answer). One answer per card (a double click sends one
  request); a 404 says the question isn't available any more, and other errors (like a rate limit)
  show the backend's message and can be tried again. The footer credits the Quick read (title linked
  to the page, source and license) and says it's AI-written and can be wrong. The questions come
  from one `GET /api/quick-checks` per visit (`hooks/useFeedQuickChecks.ts`, 20 questions in the
  feed seed's order, asked again when someone signs in or out) and are placed by
  `insertQuickChecks` in `lib/quickCheckCards.ts`; with none ready, or a failed request, the spots
  are simply skipped. `api/quickChecks.ts` drops a question whose link or license isn't one the
  backend builds, or that doesn't have 4 options. All text is plain JSX text.
- **Your videos → Mastery** (signed in only; also "Mastery" in the Profile menu and the sidebar,
  which open this tab; built in `MasteryPanel.tsx`): tiles for topics with a level, topics at
  level 2 or higher, checkpoints ready and topics that need practice, then one card per subject
  ("2 of 5 topics at level 2 or higher") listing its topics. A subject with videos of its own is
  listed first as "Math (general)", and a third-level topic shows its parent ("CISSP · Security
  Certifications"). Each topic shows "Level 2 of 5" with five small blocks, a progress bar of the
  right answers toward the next checkpoint (a native `<progress>`, so no inline styles) with "4 of
  6 right answers" and, as text, "Right answers in 2 of 3 videos" (green with a check once met; the
  bar used to mix both counts, which showed a third full with no right answers), the backend's
  one-line hint, and badges for "Checkpoint ready", "Needs practice" and "Top level". "Take checkpoint" (or "Continue checkpoint" for the open one, which also gets a
  line at the top) swaps the list for the checkpoint; "Back to Mastery" reloads the levels. A
  refused start (locked, waiting after a fail, another checkpoint open) shows the backend's
  message under that topic.
- **Placements** (same panel, "Already know a topic?"): followed topics at level 0 or 1 that have
  quizzes, ready and open ones first, 6 at a time with "Show all N". Each shows its subject, "No
  level yet" or "Level 1", the backend's hint (what's missing, or when the next try opens) and
  "Take placement" / "Continue placement". It runs in the same `CheckpointStepper` under "Genetics:
  placement for level 2"; the result reads "You passed the placement. Genetics is now level 2." or
  says another try opens tomorrow.
- **Checkpoints** (`CheckpointStepper.tsx`): the same one-question-at-a-time stepper as the video
  quiz: "Question 2 of 5", the question, "From: (video title)", its options, then the backend's
  verdict and explanation and "Next question". Above it, "Answered 2 of 5 · 1 right · 4 right to
  pass" and one segment per question. A resumed checkpoint starts at the first unanswered
  question, and Back shows earlier ones with their results. A question whose quiz was replaced
  says it was taken out and doesn't count. After the last answer, "See your result" shows "4/5"
  and "You passed. Algebra 2 is now level 3." or "You got 3 of 5 right and needed 4. You can try
  again in an hour." A checkpoint that ran out of time shows the backend's message and a way back.
  Under it: when it closes, and that checkpoints don't change points.
- **Mastery chips on videos** (`VideoCard.tsx`): a video the signed-in viewer's mastery brought
  forward carries a small chip next to its topic with the backend's reason ("Practice: Algebra 2",
  "Toward level 3"), as plain text. `useFeedPages` keeps the `asOf` the first page returned and
  sends it with every later page, so the boosts don't move while scrolling (see "Mastery in the
  feed" in api.md).
- **Length filter** (`FeedLengthFilter.tsx`): "Length: Any / Shorts / Long" in a slim bar above the
  feed, right-aligned near the up/down buttons and on phones too. A bar of its own rather than over
  the video, so it never covers the player. It's three real radio buttons in a fieldset with the
  hidden legend "Video length", so screen readers read it as one group and the arrow keys move
  between choices (the feed's ↓/↑ shortcuts leave a focused radio alone); each choice's accessible
  name also says what it means ("Shorts. Videos up to a minute long"). The choice is kept in
  `localStorage` (`lib/feedLength.ts`, key `brainfeed-feed-length`, anything but `any`, `short` or
  `long` is read as `any`) and sent as `length` with every feed request (left out for `any`).
  Changing it starts a new feed: `useFeedPages` clears the videos, forgets `asOf`, asks for page 0
  and throws away a page still loading for the old choice. Readings, flashcards and the other cards
  stay as they are, since they're placed by video count.
- **Checkpoint cards** (`CheckpointFeedCard.tsx`): for signed-in users, each topic with a
  checkpoint ready (or open) gets one "Checkpoint ready: Algebra 2" card in the feed, after the 9th
  video of every 10 (9, 19...; the 8th already has a Flashcards card and the 10th a Quick read, so
  this is the spot with a video on both sides). "Take checkpoint" runs the stepper right in the
  card, and its content scrolls inside on a short screen (↓/↑ scroll it first). The list comes from
  `GET /api/me/mastery` once per feed visit (`hooks/useReadyCheckpoints.ts`) and is placed by
  `insertCheckpoints` in `lib/feedItems.ts`; guests and a failed request just get no cards.
- **Your videos → Flashcards** (signed in only; also "Flashcards" in the Profile menu and the
  sidebar, which open this tab): tiles for cards due now, cards in the deck (of 500), cards in box
  5 and cards reviewed this visit, then **Study**: the cards due when the tab opened, one at a
  time. Flip it (Space or Enter), then "Got it" or "Still learning"; the server moves it between
  the Leitner boxes and it leaves the session. When none are left it says "Done for now", how the
  session went and the date of the next review. **All cards** lists every card with its box, next
  review and where it came from, with a button to remove it. A card reviewed or removed in another
  tab is skipped. Built in `FlashcardStudyPanel.tsx`.
- **Under each video:** "YouTube" opens the video on youtube.com in a new tab, and "Copy link"
  copies that link. Copying needs https or localhost; otherwise the button says "Couldn't copy".
- **Summary tiles** at the top of Watch history (videos watched, today, channels, top channel) and
  Your videos (saved, study notebook, playlists, liked) use the `StatTile` component. Watch history
  is also grouped into Today, Yesterday, This week and Older. If the history fails to load, the
  page says so with a "Try again" button instead of showing the empty state.
- **Login page:** on screens 1024px and wider, a panel next to the form says what BrainFeed does
  (`ProductPitch.tsx`). It lists only features that exist, and its subject counts come from
  `/api/topics`, so they're always real. Add features to it as they ship, not before.
- **Type a topic** (interests page, `TopicFinder.tsx`): one box. As you type, topics we already
  have are suggested from the list the page loaded (no request per keystroke; arrow keys and
  click work) and the subject list below narrows to match. Enter (or "Add") picks it:
  - a topic we have, even in another case or plural ("black hole"), is picked right away in the
    browser: "Added Algebra 2 to your topics" or "You already follow Algebra 2"
  - anything else goes to `POST /api/me/topics`, which answers in well under a second. A likely
    typo picks the close topic ("calculas" gives Calculus) with an "Add “calculas” instead" button;
    otherwise the topic is made on the spot under a quick guess at its subject (a keyword list,
    then words shared with topics we have, else **Explore**), followed for you, and its YouTube
    search starts right away. Signed-in users only; guests are asked to log in.
  - in the background the model then reviews it (`TopicReviewer`): it moves it to a better
    subject (or a new one, like "Cooking"), writes a better YouTube search ("CompTIA Security+
    exam prep"), and removes it if it's harmful (see [ai-features.md](ai-features.md)).
  Topics users added have a small sparkle next to their name. Picks made while typing are kept.
- **Your videos** (Profile menu): tabs for Saved (the Study notebook, then playlists), Learning
  progress, Review, Flashcards and Mastery (signed-in users), Liked and Disliked. ←/→, Home and End move between the
  tabs; Enter or Space opens one. "Study notebook" in the Profile menu or the
  sidebar opens the same page scrolled to the notebook. The notebook searches titles, creators and
  note text, filters by videos with or without a note, and downloads all notes as a text file; the
  pencil opens a note (up to 2,000 characters, Ctrl+Enter saves, an unsaved draft asks before
  closing it, switching tabs or leaving the page). The progress rules are in [api.md](api.md#learning-progress).
- **Admin** (Profile menu, admins only): needs two-step verification. The page checks it first
  (`fetchMfaStatus`) and, while it's off, shows only a "Turn on two-step verification" card with a
  "Go to Account" button and asks the backend for nothing admin-only; the backend refuses every
  `/api/admin/*` request from such an admin anyway (403 with `TWO_STEP_REQUIRED` in `api/admin.ts`,
  which must match `AdminController.TWO_STEP_REQUIRED`), and the page swaps to the same card if an
  admin request gets that answer later (say, two-step was turned off in another tab). With it on,
  the top is a short **Overview**: the five site totals plus "Needs attention" tiles (topics waiting
  for or held from the AI review, reported quizzes, failed events in the loaded security log),
  counted from lists already loaded. Each tile is a button that opens its tab, already filtered
  (Topics on "Needs review", the security log on "Failures only"). Below that is a tab bar (Users,
  Videos, Topics, Reported quizzes, Quick reads, Flashcards, Quick checks, Activity; arrow keys/Home/End move between tabs,
  counts on Topics and Reported quizzes when something is waiting). Only the open tab is drawn, and
  the open tab is kept in `sessionStorage` (`brainfeed.admin.tab`) so coming back keeps it. Each list
  has a toolbar (search, filter buttons or a select, and a "12 shown" line; a server search that
  comes back with 50 rows says "Showing the newest 50. Narrow the search to see others.") and scrolls
  in its own box with a sticky header, so the page stays short. Filters on the server (re-run on
  change; only the newest answer is kept): user status, video topic (a subject includes its topics),
  Quick read status ("Nothing found yet" also lists topics a source never looked up) and source, and admin action type plus
  text. Filters on the page: banned videos by text, topics by status and name, reported quizzes by
  reason (and sorted by most reported or newest report), and the security log by event, failures
  and text. Videos switches between "In the feed" and "Banned", with ban-by-link on top; Activity
  switches between admin actions (with the CSV download) and the security log. Each tab is its own
  component in `components/admin/` (`UsersTab`, `VideosTab`, `TopicsTab`, `QuizReportsTab`,
  `ReadingsTab`, `FlashcardsTab`, `QuickChecksTab`, `ActivityTab`, `AdminOverview`); the page keeps the shared state
  and requests, except **Flashcards**, which loads its own list when opened: the 50 newest
  flashcard sets (searchable by title) with every card, who wrote them and how many people saved
  them, and "Rewrite" (with a reason) to delete a bad set, and the copies people saved, so a new
  one is written the next time its video or Quick read is opened. **Quick checks** works the same
  way: the 50 newest Quick check sets with every question, its options (the answer marked
  "(answer)"), the explanation, who wrote them and how many people answered, and "Rewrite" (with a
  reason) to delete a bad set and everyone's answers so the background writer writes it again.
  **Reported quizzes** lists videos by report count with the summary, every
  question with its answer marked, the explanation, the reason counts and what reporters typed;
  "Rewrite" (a new quiz is written the next time the video is opened; points stay) and "Dismiss"
  (keeps the quiz, clears the reports) each ask for a reason first. **Quick reads** searches topics
  by name, one row per topic and source, with the source, the page or paper, when it was fetched
  and whether it's hidden ("Hidden (whole topic)" for a topic hidden as a whole); "Refresh" has that
  source look it up again within about 10 minutes, "Hide" (with a reason; only for a stored reading)
  stops showing that one source's read until "Unhide", even across refreshes. "Unhide all" undoes a
  whole-topic hide. A wiki reading's Commons picture shows small with its credit (`CommonsPicture`,
  checked like the feed's), and "Hide picture" (with a reason) takes that file off every Quick read
  and keeps refreshes from bringing it back. "Hidden pictures (N)" lists the hidden files (name
  linked to its Commons page, the picture itself isn't loaded again), where it was hidden, why and
  by whom, with "Allow picture again". All of it is shown as plain text, and a link is only shown if
  it matches its source's pattern (same check as the feed).
  Tables say "Loading…" until the first answers arrive, and only one ban, unban, hide or refresh
  runs at a time, so a double click sends one request.
- **Account** (Profile menu and sidebar, signed-in users only): your username, email and when you
  joined, "Daily goal" (Casual 3, Regular 5, Serious 10 or Intense 20 a day, saved as soon as one
  is clicked, with what counts and how streak freezes work; `DailyGoalCard.tsx`), "Show me on the
  leaderboard" (on by default, saved as soon as it's clicked; `LeaderboardVisibilityCard.tsx`), "Change username", "Change password", "Two-step verification" (`TwoStepCard.tsx`) and
  "Delete account". Changing the username or
  password needs your current password; the new username shows in the header straight away, and a
  new password signs you out on your other devices but keeps you signed in here
  (`ChangeUsernameCard.tsx`, `ChangePasswordCard.tsx`). Deleting needs your password and a ticked "I understand" box; the
  button sends one request at a time. After it's done the app goes straight to the login page
  (the backend has already ended every session, so there's no logout call). A wrong password shows
  the backend's message and keeps you signed in. With two-step verification on, changing the
  password and deleting the account also show a "Two-step code" field (`TwoStepCodeField.tsx`: an
  app code or a recovery code) and the button stays off until it's filled in; the code is only sent
  then. After a failed try the code field is emptied (a used code can't be used again) but the
  passwords stay. The page learns whether two-step is on from `TwoStepCard`'s `onEnabledChange`.
  Built in `AccountPage.tsx`.
- **Two-step verification** (Account page, `TwoStepCard.tsx`): "Set up" asks for the password,
  then shows a QR code and the key as text for typing in by hand, then needs a 6-digit code from
  the app to turn it on. Turning it on signs you out on your other devices (this browser stays
  signed in), and the card says so. The 10 recovery codes are shown once, with "Copy codes". When it's on,
  the card shows how many recovery codes are left, and "New recovery codes" and "Turn off" both
  need the password and a code (from the app or a recovery code). The QR code is drawn by
  `QrCode.tsx` as SVG rectangles from the grid the backend sends (no QR package and no HTML
  strings); `api/mfa.ts` refuses a grid that isn't a square of `0`s and `1`s.
- **Logging in with two-step verification** (`LoginPage.tsx`): after the right password the page
  asks for the 6-digit code (`autocomplete="one-time-code"`, numeric keyboard), or with "Lost your
  phone? Use a recovery code", a recovery code. The password is cleared from the page at that
  point. "Start over" goes back to the password form.
- **Leaderboard:** the top 20 by quiz points, with a "This week" / "All time" toggle, your own
  rank, points, right answers and streak (even outside the top 20), and "Update leaderboard" to
  reload (if that fails, the last board stays with the error above it). Guests see the board and a
  line asking them to log in. If you turned "Show me on the
  leaderboard" off, you still see your place (and yourself in the top 20), with a line saying only
  you can see it. Built in `LeaderboardPage.tsx`.
- **Keyboard:** ↓ or J for the next card, ↑ or K for the previous one, and on the video in view
  L to like, D for "didn't like" (again to undo either), S to open its save menu and Q to start
  (or jump to) its summary and quiz. ? opens the list of shortcuts (`ShortcutsDialog`, also from
  the keyboard button under the feed's ↑/↓ buttons). The rules are in `lib/feedShortcuts.ts`:
  nothing fires while typing in a field, with Ctrl, Alt, Meta or Shift held (Shift is fine for ?),
  inside an open dialog or menu, or while a modal is open. L, D, S and Q press the card's own
  buttons (marked `data-shortcut` in `VideoCard` and `SaveMenu`), so they do exactly what a click
  does; a short note under the feed says what happened, "Log in to save videos." for a guest's S,
  and that the shortcut is for videos on any other card. The Profile menu closes with
  Escape or a click outside it. With "reduce motion" turned on in the OS, these and the other
  scroll jumps happen at once instead of gliding (`lib/motion.ts`).

## Adding a page

Every signed-in page uses the same template, `PageLayout`. It draws the header and Profile menu,
the title and "Back to feed", so a new page only contains its own content:

```tsx
import PageLayout, { type PageNavigation } from '@/components/layout/PageLayout';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';

export default function QuizPage(navigation: PageNavigation) {
  return (
    <PageLayout {...navigation} name="quiz" title="Quiz" description="Test what you just watched.">
      <Card>
        <CardHeader>
          <CardTitle>Question 1</CardTitle>
        </CardHeader>
        <CardContent>...</CardContent>
      </Card>
    </PageLayout>
  );
}
```

The BrainFeed logo on the new page goes back to the feed automatically, and keyboard focus moves
to the page's title when it opens (the menu item that was clicked is gone by then). Then wire it up:

1. In `components/layout/PageLayout.tsx`, add `onShowQuiz?: () => void` to `PageNavigation`.
2. In `pages/FeedPage.tsx`, add `'quiz'` to the `view` state's type, add
   `onShowQuiz: () => setView('quiz')` to the `navigation` object, and render
   `<QuizPage {...navigation} />` when `view === 'quiz'`.
3. In `components/FeedHeader.tsx`, add a Profile menu item that calls `onShowQuiz` (and in
   `FeedSidebar.tsx` if it belongs in the left column too).
4. Add `QuizPage.test.tsx` next to it.

Pages opened from the Profile menu are loaded with `React.lazy` (see the top of `FeedPage.tsx`), so
their code only downloads the first time someone opens them. Import a new page the same way and
render it inside `<Suspense fallback={<PageLoading />}>`. In tests, wait for the page with
`await screen.findByRole(...)` rather than `getByRole`, since it appears a moment later.

Full-screen steps before the feed (like login) use `AuthLayout` instead.

## Performance notes

- `VideoCard` is memoized. Handlers `FeedPage` passes to it must keep the same identity between
  renders, so wrap them in `useStableCallback` (`lib/useStableCallback.ts`); otherwise every card
  re-renders on each scroll step.
- Scrolling the feed only asks the backend for the next page of 10 videos (one `/api/feed` request
  each); Quick reads are fetched once per visit, and nothing else is requested per card until play
  or "Summarize and quiz me" is pressed. A minute of fast scrolling (a card a second) is about 6
  feed requests plus the thumbnails from `i.ytimg.com`, which load lazily. Each thumbs vote adds a
  re-read from page 0 (see "Thumbs up / down" above).
- Only Inter's latin and latin-ext files are loaded (`styles/index.css`). Titles in other scripts
  fall back to the system font.
- `styles/index.css` tells Tailwind not to scan `dist/`. Inside the container Tailwind can't see
  the repo's `.gitignore`, and without that line every second build pulled ~10 kB of unused classes
  out of the previous bundle.
- `lib/motion.ts`'s `scrollBehavior()` gives `'smooth'`, or `'auto'` for reduced motion. Use it for
  any `scrollTo`/`scrollBy`/`scrollIntoView` call; the CSS rule doesn't cover scrolling started
  from code.
- The logo is a 144 px wide PNG, twice its largest size on screen. Keep replacements that small.
- To save a file from the browser, use `saveFile()` in `lib/download.ts`. It always frees the
  object URL, even if the click fails. For a file the backend sends (like a CSV export), use
  `downloadFile()` in `api/client.ts`, which also turns errors into the usual `ApiError`.

## Where things go

- **Data loading for the feed** lives in hooks under `src/hooks/`, one job each: `useFeedPages`
  (paging, "still finding videos" checks, restarting after a vote), `useVideoFeedback` (thumbs),
  `useSavedVideos` (Study notebook bookmarks), `usePlaylists`, `useWatchTimes`, `useTopics` and
  `useReadings`. `FeedPage.tsx` puts them together and handles scrolling and switching screens.
- **The admin page** keeps its state and requests in `pages/AdminPage.tsx`; the pieces it's drawn
  with (section box, search form, reason form, reported quiz card, security log table, labels) are
  in `components/admin/`.
- **Limits and fixed values get a name.** Input limits that must match the backend (username,
  two-step codes, playlist names, admin reasons and searches) are in `validation.ts` next to the
  backend file they copy; a value only one file uses is a named constant at the top of that file
  (like `STUDY_POLL_MS` in `StudyBox.tsx`). YouTube addresses are in `lib/youtube.ts`; HTTP
  statuses are `HttpStatus` in `api/client.ts`, with `isSessionExpired(err)`, `isRateLimited(err)`
  and `messageFromServer(err)` for the usual checks.
- **Input checks** run before anything is sent and show a plain message in an `Alert` next to the
  form. Two-step code boxes use `validateAppCode`, `validateRecoveryCode` or `validateTwoStepCode`,
  which refuse letters in an app code, decimals, minus signs, the wrong length and anything longer
  than the backend reads, so a typo never uses up one of the few guesses the backend allows. Text
  boxes trim spaces, keep their submit button off while empty or only spaces, and set `maxLength`
  to the backend's limit.
- **Cleanup:** every effect that adds a listener, timer or `IntersectionObserver` removes it in its
  cleanup, and requests whose answer may come after the component is gone check a `cancelled`
  flag (or a run counter) before setting state.

## Adding a shadcn/ui component

Copy the component's code from ui.shadcn.com (the "Manual" install tab) into
`src/components/ui/`. Imports like `@/lib/utils` already work. Two rules:

- **Avoid components that pop up or position themselves** (Dropdown Menu, Popover, Tooltip,
  Select) unless you really need one. They use Radix, which positions things with inline
  styles and is hard to test. Our menus use a styled `<details>` element instead (see
  `FeedHeader.tsx`). For a modal, use `ui/dialog.tsx`: a small dialog in shadcn's style without
  Radix that keeps Tab inside it, closes with Escape or a click outside, and gives focus back.
- **New npm packages need a check first:** run `npm audit`, and don't install a version released in
  the last two weeks. Brand-new releases are where supply-chain attacks hide.

## Course requirements checklist

| Requirement | Where |
|---|---|
| Classes and ids | Tailwind classes everywhere, plus named classes used as hooks (`feed-list`, `video-card`, `auth-backdrop`, ...). Ids on every page (`login-page`, `feed-page`, `admin-page`, ...), on form fields (`email`, `password`), and on headings that label sections |
| `display: flex` | Tailwind's `flex` class, used across the app (`FeedHeader.tsx`, `PageLayout.tsx`, `VideoCard.tsx`, ...) |
| CSS animation or transition | `@keyframes fade-in-up` (pages and cards slide in) and `@keyframes pop` (thumbs up/down) in `styles/index.css`; transitions on buttons, links, the menu chevron, the play button and table rows |
| 2+ font properties changed | `styles/index.css` base layer: `font-family` (Inter), `font-size`, `line-height`, `letter-spacing`, and `font-weight` on headings |
| 2+ box model properties changed | `margin` on `body` in `styles/index.css`; `padding`, `border`, `border-radius` and `margin` through Tailwind (`p-4`, `border`, `rounded-xl`, `mt-2`) on every card and button |
| Unobtrusive JavaScript | `index.html` has no inline scripts or `on...=` attributes. All behavior is attached from TypeScript modules, and the production Content-Security-Policy blocks inline scripts and handlers anyway |
| 10+ functions | 100+ in `src/` (not counting tests), e.g. `handleSubmit`, `switchMode`, `toggle`, `loadPage`, `scrollFeed`, `changeFeedback`, `changePlaylists`, `runAction`, `parseYoutubeId`, `closeMenu`, `cn` |
| 20+ event listeners | 60+: `onClick`, `onChange` and `onSubmit` handlers on every page; `keydown` listeners for the feed's shortcuts (↑/↓/J/K, L, D, S, Q, ?) and for closing the Profile menu, the Save menu and the shortcuts dialog with Escape; `pointerdown`/`mousedown` listeners for closing those menus by clicking outside; and two `IntersectionObserver`s (infinite scroll, pausing off-screen videos) |
| Images, CSS and JS in separate folders | Images in `src/assets/`, CSS in `src/styles/`, and the code in `src/pages/`, `src/components/`, `src/hooks/`, `src/api/` and `src/lib/` (plus the `main.tsx` and `App.tsx` entry files) |

TypeScript counts as JavaScript here; it compiles to plain JavaScript.
