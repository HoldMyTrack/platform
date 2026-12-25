/** A kind of path a leg can follow, by the server's id and in the person's language. */
export interface PathKind {
  id: string;
  label: string;
  /** The longest leg along it, in a straight line. */
  max_km: number;
}

/** The kinds the server offers, the one Draw starts with first (web.AppPage's PathKinds). */
export const PATH_KINDS: readonly PathKind[] = JSON.parse(document.querySelector<HTMLMetaElement>('meta[name="path-kinds"]')?.content || '[]') as PathKind[];
