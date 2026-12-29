import { useId, type ReactNode } from 'react';
import { ChevronDown } from 'lucide-react';

interface PanelSectionProps {
  title: string;
  /** What is in it, said while it is closed. */
  summary?: string;
  open: boolean;
  onToggle: () => void;
  testId: string;
  children: ReactNode;
}

/** A section of Draw's or Edit's panel. Closed, its content is hidden and not unmounted: photos being
 *  prepared carry on, and what was changed stays. */
export function PanelSection({ title, summary, open, onToggle, testId, children }: PanelSectionProps) {
  const id = useId();
  return (
    <section className="panel-section">
      <h3 className="panel-section__heading">
        <button type="button" className="panel-section__toggle" aria-expanded={open} aria-controls={id} onClick={onToggle} data-testid={testId}>
          <span className="draw-group__title panel-section__title">{title}</span>
          {!open && summary && <span className="panel-section__summary">{summary}</span>}
          <ChevronDown size={18} className="panel-section__chevron" aria-hidden="true" />
        </button>
      </h3>
      <div id={id} className="panel-section__body" hidden={!open}>
        {children}
      </div>
    </section>
  );
}
