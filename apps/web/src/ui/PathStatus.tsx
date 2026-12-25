import { findingText, type Finding } from '../draw/finding.ts';
import { t } from '../i18n/index.ts';

/** That paths are being looked up, on a line that keeps its place while there is nothing to say. */
export function PathStatus({ finding }: { finding: Finding | null }) {
  return (
    <p className="path-status" role="status" data-testid="path-status">
      {finding && (
        <>
          <span className="path-status__spinner" aria-hidden="true" />
          {t(findingText(finding), { n: finding.left })}
        </>
      )}
    </p>
  );
}
