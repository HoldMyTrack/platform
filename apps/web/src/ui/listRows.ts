/**
 * Whether the rows read for `loadedKey` still stand for `queryKey` (both serialised ListRequests)
 * while its own read is in flight. A move of the map keeps the last area's rows until the new
 * ones land; a Trip opened, closed or switched shows none of the last list's, which belong to
 * something else.
 */
export function rowsStandFor(queryKey: string | null, loadedKey: string | null): boolean {
  if (loadedKey === queryKey) return true;
  if (queryKey === null || loadedKey === null) return false;
  return isArea(queryKey) && isArea(loadedKey);
}

/**
 * `loadedKey` once it is the query's own read, else null. A read can land after its query has
 * changed, as when a Trip opens while the area's read is resolving; a caller that acts on each new
 * list, such as the camera flight onto a Trip, must not take that read for the new query's (#1032).
 */
export function landedKey(queryKey: string | null, loadedKey: string | null): string | null {
  return loadedKey === queryKey ? loadedKey : null;
}

function isArea(key: string): boolean {
  return 'area' in (JSON.parse(key) as object);
}
