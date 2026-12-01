// Runs before every test file (vite.config.ts, test.setupFiles).
import { configure } from '@testing-library/react';

// findBy... and waitFor give up after 1 second by default. Role queries on the big pages are slow
// on a busy machine (GitHub's runners, or all test files at once), and a test that would pass
// failed only because it ran out of time. A real failure still fails, just a few seconds later.
configure({ asyncUtilTimeout: 5000 });
