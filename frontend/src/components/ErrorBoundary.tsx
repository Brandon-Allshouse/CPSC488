import { Component, type ErrorInfo, type ReactNode } from 'react';
import { CircleAlert, RefreshCw } from 'lucide-react';
import { Button } from '@/components/ui/button';

interface Props {
  children: ReactNode;
}

// failed: something below crashed, so show the reload message instead of the app.
interface State {
  failed: boolean;
}

/**
 * Catches a crash anywhere in the app so the screen is never left blank. The likeliest cause is a
 * page's code failing to download (a dropped connection, or a new build replaced the old files),
 * which a reload fixes. Has to be a class: React only offers error catching that way.
 */
export default class ErrorBoundary extends Component<Props, State> {
  state: State = { failed: false };

  static getDerivedStateFromError(): State {
    return { failed: true };
  }

  // Kept in the browser console for whoever is debugging; nothing is sent anywhere.
  componentDidCatch(error: Error, info: ErrorInfo) {
    console.error('BrainFeed crashed', error, info.componentStack);
  }

  render() {
    if (!this.state.failed) return this.props.children;
    return (
      <div className="flex min-h-dvh flex-col items-center justify-center gap-4 px-4 text-center" role="alert">
        <CircleAlert aria-hidden="true" className="size-8 text-destructive" />
        <p className="text-lg font-semibold">Something went wrong</p>
        <p className="max-w-sm text-sm text-muted-foreground">
          This page couldn&apos;t be shown. Reloading usually fixes it, and you&apos;ll stay logged in.
        </p>
        <Button onClick={() => window.location.reload()}>
          <RefreshCw aria-hidden="true" />
          Reload page
        </Button>
      </div>
    );
  }
}
