import { useEffect, useState } from 'react';
import { listAccountTypes } from '../api.ts';
import type { TypeFacet } from './trackFacets.ts';

/** Every type the account's tracks use, for a Type picker (`SPEC.md` FR-5.5): the map's list has
 *  only those in view. Empty until read, and when it can't be. */
export function useAccountTypes(): TypeFacet[] {
  const [types, setTypes] = useState<TypeFacet[]>([]);
  useEffect(() => {
    const aborter = new AbortController();
    listAccountTypes(aborter.signal).then(setTypes, () => {});
    return () => aborter.abort();
  }, []);
  return types;
}
