import { useId, type ReactNode, type Ref } from 'react';
import { ChevronDown } from 'lucide-react';

interface PanelSectionProps {
  title: string;
  /** What is in it, said while it is closed. */
  summary?: string;
  /** The summary is something that went wrong. */
  problem?: boolean;
  open: boolean;
  onToggle: () => void;
  testId: string;
  ref?: Ref<HTMLElement>;
  children: ReactNode;
}

/** A section of Draw's or Edit's panel. Closed, its content is hidden and not unmounted: photos being
 *  prepared carry on, and what was changed stays. */
export function PanelSection({ title, summary, problem = false, open, onToggle, testId, ref, children }: PanelSectionProps) {
  const id = useId();
  return (
    <section ref={ref} className="panel-section">
      <h3 className="panel-section__heading">
        <button type="button" className="panel-section__toggle" aria-expanded={open} aria-controls={id} onClick={onToggle} data-testid={testId}>
          <span className="draw-group__title panel-section__title">{title}</span>
          {!open && summary && <span className={`panel-section__summary${problem ? ' panel-section__summary--problem' : ''}`}>{summary}</span>}
          <ChevronDown size={18} className="panel-section__chevron" aria-hidden="true" />
        </button>
      </h3>
      <div id={id} className="panel-section__body" hidden={!open}>
        {children}
      </div>
    </section>
  );
}
