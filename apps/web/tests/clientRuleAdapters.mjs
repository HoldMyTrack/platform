// Each shared rule (testdata/client-rules/README.md) as a function of a case's input, for the
// suite and for scripts/generate-rule-cases.mjs. Plain .mjs so tsc leaves it alone; Node strips
// the types from the imported .ts modules itself.
import { basemapStatus } from '../src/map/basemapStatus.ts';
import { satelliteLook, satelliteStatus } from '../src/map/satelliteStatus.ts';
import { openingView } from '../src/map/openingView.ts';
import { fitBoxes, selectionBoxes } from '../src/map/cameraRules.ts';
import { areaLoad } from '../src/map/areaLoad.ts';
import { fogLevelInView, fogLevelPick } from '../src/map/fogLevels.ts';
import { placeLabel } from '../src/map/fogPlaceLabel.ts';
import { dateFilterBounds, dateFilterLabel, setDateFilter } from '../src/ui/dateFilter.ts';
import { distanceBounds, nextDistanceFilter, passesFilters, typeFacets, wholeDistanceBounds } from '../src/ui/trackFacets.ts';
import { typeOptions, typeSearch } from '../src/ui/pickerSearch.ts';
import {
  applyEdit,
  applyEditStretched,
  breakOp,
  bridgeOp,
  chopOp,
  cumulativeDistances,
  foldEdit,
  moveOp,
  splitPoint,
} from '../src/ui/editRouteOps.ts';
import { nearestKnob, stepKnob, tapKnob, toolOutcome } from '../src/ui/routeTools.ts';
import { insertionPoint, needsLift } from '../src/map/mapLayers.ts';
import { pendingAnswer, pendingBatches, pendingChange, pendingWatched } from '../src/map/pending.ts';
import { deleteDone } from '../src/apiError.ts';
import { attachmentName } from '../src/attachmentName.ts';
import { creditLine, keepsPin, placeBox, reusesOutcome, searchText } from '../src/map/placeSearch.ts';
import { emptyReason, pageQuery, pager } from '../src/library/libraryState.ts';
import { fieldWrites } from '../src/ui/editSave.ts';
import { downloadBlock } from '../src/ui/downloadTarget.ts';
import { folderClick, isFolded } from '../src/ui/tripFold.ts';
import { drawOrder } from '../src/ui/privateLocationPick.ts';
import { clusterPoints, photoMarkerLayout, photoMarkerSize } from '../src/map/photoClusters.ts';
import { photoGroupAction, photoScopeFor } from '../src/map/photoMarkerItems.ts';
import { distanceBandParts, distanceParts, durationParts, totalDistanceParts } from '../src/ui/formatParts.ts';
import { fractionAt, photoRoute, pointAt, startFraction } from '../src/ui/photoRoute.ts';
import { clampView, fitSize, panBy, zoomAt } from '../src/ui/photoZoom.ts';
import { trackTimeZone } from '../src/ui/timeZone.ts';
import { boldTracks, infoShowsBands, invertedChecks, masterCheckboxTap, targetSummaryKind, toggledVisibility, toolbarTarget } from '../src/map/selection.ts';
import { statsCardPlacement, statsOffered } from '../src/map/exportStats.ts';
import { emptySelection, initialSession, mapSessionReducer } from '../src/map/session.ts';
import { planBox } from '../src/plans/planRules.ts';
import { planGoogleUrl, planStartAppleUrl, planStartGoogleUrl, planTravelMode, planWaypoints } from '../src/plans/planDirections.ts';
import { cameraEnd, cameraStep, cardFor, nextStep, stepChanges, tourStart } from '../src/ui/tour/tourRules.ts';


const sorted = (set) => [...set].sort();
const framable = (a) => ({ bbox: a.bbox ?? null, pending: a.pending ?? false, private: a.private ?? false });

export const rules = {
  openingView: ({ boxes, viewport }) => openingView(boxes, viewport),
  fitBoxes: ({ tracks }) => fitBoxes(tracks.map(framable)),
  selectionBoxes: ({ tracks }) => selectionBoxes(tracks.map(framable)),
  planBox: ({ route }) => planBox({ route }),
  planWaypoints: ({ route, between }) => planWaypoints(route, between),
  planTravelMode: ({ kind }) => planTravelMode(kind),
  planGoogleUrl: ({ points, mode }) => planGoogleUrl(points, mode ?? null),
  planStartGoogleUrl: ({ route }) => planStartGoogleUrl(route),
  planStartAppleUrl: ({ route }) => planStartAppleUrl(route),
  areaLoad: ({ zoom, listed, total }) => areaLoad(zoom, listed, total ?? null),
  fogLevelInView: ({ levels, zoom, locked }) => fogLevelInView(levels, zoom, locked ?? null),
  fogLevelPick: ({ levels, zoom, locked, picked }) => fogLevelPick(levels, zoom, locked ?? null, picked),
  fogPlaceLabel: ({ props, catalog }) => placeLabel(props, (key) => catalog.includes(key)),
  dateFilterSet: ({ current, end, value, bounds }) => setDateFilter({ after: current.after ?? null, before: current.before ?? null }, end, value ?? null, bounds),
  dateFilterLabel: ({ after, before }) => dateFilterLabel({ after: after ?? null, before: before ?? null }),
  dateFilterBounds: ({ earliest, latest, today }) => dateFilterBounds(earliest ?? null, latest ?? null, today),
  satelliteStatus: ({ on, loaded, failed, waitedMs }) => {
    const status = satelliteStatus(loaded, failed, waitedMs);
    return { status, look: satelliteLook(on, status) };
  },
  tourStart: ({ requested, isDemo, hasTracks, seen }) => tourStart({ requested, isDemo, hasTracks: hasTracks ?? null, seen }),
  tourCard: ({ event, seen, touring }) => cardFor(event, seen, touring),
  tourCamera: ({ start, shown, current, step }) => {
    const toView = (v) => (v ? { center: [v.lon, v.lat], zoom: v.zoom } : null);
    const fromView = (v) => (v ? { lon: v.center[0], lat: v.center[1], zoom: v.zoom } : null);
    const camera = { start: toView(start), shown: toView(shown) };
    if (!step) return { start: null, shown: null, move: fromView(cameraEnd(camera)) };
    const { camera: next, move } = cameraStep(camera, { view: toView(step.view), tab: step.tab }, toView(current));
    return { start: fromView(next.start), shown: fromView(next.shown), move: fromView(move) };
  },
  tourStep: ({ now, step, restore }) => stepChanges(now, step ?? null, restore),
  tourNextStep: ({ shown, from, dir }) => {
    const steps = shown.map(() => ({ anchor: 'shared' }));
    return nextStep(steps, from, dir, (step) => shown[steps.indexOf(step)]);
  },
  pendingCheck: ({ pending, awaiting, listed, stillPending }) => {
    const watched = pendingWatched(pending, awaiting);
    const { moved, finished } = pendingAnswer(watched, stillPending, new Set(listed));
    return { watched, moved, finished: sorted(finished) };
  },
  pendingBatches: ({ ids, size }) => pendingBatches(ids, size),
  attachmentName: ({ header }) => attachmentName(header ?? null),
  placeSearchText: ({ text }) => searchText(text),
  placeSearchReuse: ({ outcome }) => reusesOutcome(outcome),
  placeSearchCredit: ({ source, demo }) => creditLine(source, demo),
  placeSearchPin: ({ pickedFor, text }) => keepsPin(pickedFor ?? null, text),
  placeBox: ({ bbox }) => placeBox(bbox),
  libraryPageQuery: ({ state, allTypes }) =>
    pageQuery({ ...state, distance: state.distance && { min: state.distance.min, max: state.distance.max ?? Infinity }, dates: { after: state.after ?? null, before: state.before ?? null } }, allTypes),
  libraryPager: ({ page, total, pageSize }) => pager(page, total, pageSize),
  downloadBlock: ({ tracks, plainTracks, max }) => {
    const target = tracks ?? Array.from({ length: plainTracks }, (_, i) => ({ id: String(i), pending: false, private: false }));
    const block = downloadBlock(target, max ?? undefined);
    return block === null || block.kind === 'too_many' ? block : { kind: block.kind, track: block.track.id };
  },
  tripFold: ({ foldedId, openId, clicked }) => {
    if (clicked == null) return { foldedId, open: false, folded: isFolded(foldedId, openId) };
    const click = folderClick(foldedId, openId, clicked);
    return { ...click, folded: isFolded(click.foldedId, click.open ? clicked : openId) };
  },
  libraryEmptyReason: ({ state, total, anyTrack }) =>
    emptyReason({ ...state, sort: 'started', desc: true, page: 1, dates: { after: state.after ?? null, before: state.before ?? null } }, total, anyTrack),
  editWrites: ({ tracks, type, name, description, written, unsure }) =>
    fieldWrites(tracks, tracks.length === 1, type, name, description, new Map(written.map(({ id, ...fields }) => [id, fields])), new Set(unsure)).map(({ id, fields }) => ({ id, ...fields })),
  deleteDone: ({ status }) => deleteDone(status),
  privateDrawOrder: ({ saved, editing }) => drawOrder(saved.map((id) => ({ id })), editing ? { id: editing } : null).map((l) => l.id),
  pendingChange: ({ previous, now, awaiting, listed }) => {
    const change = pendingChange(new Set(previous), now, new Set(awaiting), new Set(listed));
    return { started: change.started, finished: change.finished, left: sorted(change.left), landed: sorted(change.landed), awaiting: sorted(change.awaiting), pending: sorted(change.pending) };
  },
  boldTracks: ({ checked, focused }) => boldTracks(new Set(checked), focused ?? null),
  masterCheckboxTap: ({ listed, checked }) => masterCheckboxTap(listed, checked),
  targetSummaryKind: ({ checked, targets }) => targetSummaryKind(checked, targets),
  infoShowsBands: ({ checked, focused, bands }) => infoShowsBands(toolbarTarget(new Set(checked), focused ?? null), focused ?? null, bands),
  toolbarTarget: ({ checked, focused }) => sorted(toolbarTarget(new Set(checked), focused ?? null)),
  statsOffered: ({ checked, tripId }) => statsOffered(new Set(checked), tripId ?? null),
  statsCardPlacement: ({ width, height, card }) => statsCardPlacement(width, height, card),
  targetVisibility: ({ hidden, target }) => sorted(toggledVisibility(new Set(hidden), new Set(target))),
  photoScope: ({ mode, editWindowIds, focused, tripId }) => photoScopeFor(mode, editWindowIds ?? null, focused ?? null, tripId ?? null),
  photoGroup: ({ photos }) => photoGroupAction(photos),
  distanceBounds: ({ tracks }) => distanceBounds(tracks),
  distanceFilter: ({ bounds, current, knob, value, system }) => nextDistanceFilter(bounds, current, knob, value, system),
  distanceWholeBounds: ({ bounds, system }) => wholeDistanceBounds(bounds, system),
  typeFacets: ({ tracks, distanceFilter }) => typeFacets(tracks, distanceFilter ?? null),
  typeSearch: ({ options, query, maxLength }) => typeSearch(options, query, maxLength),
  typeOptions: ({ current, known }) => typeOptions(current, known),
  passesFilters: ({ track, excludedTypes, distanceFilter }) => passesFilters(track, new Set(excludedTypes), distanceFilter ?? null),
  trackZone: ({ own, account }) => trackTimeZone(own ?? undefined, account ?? undefined) ?? null,
  photoClusters: ({ points, radius }) => clusterPoints(points, radius),
  photoMarkerSize: ({ zoom }) => photoMarkerSize(zoom),
  basemapStatus: ({ loaded, failed, waitedMs }) => basemapStatus(loaded, failed, waitedMs),
  photoMarkerLayout: ({ points, zoom, activeId, loneId, width, height, scale }) =>
    photoMarkerLayout(points, zoom, activeId ?? null, loneId ?? null, { width, height }, scale),
  photoRoutePoint: ({ points, stretches, fraction }) => pointAt(photoRoute(points, stretches ?? [0]), fraction),
  photoRouteFraction: ({ points, stretches, t }) => fractionAt(photoRoute(points, stretches ?? [0]), t),
  photoRouteStart: ({ points, anchor, placed, anchors }) =>
    startFraction(photoRoute(points), anchor ?? null, new Map(Object.entries(placed)), new Map(Object.entries(anchors))),
  photoFit: ({ image, stage }) => fitSize(image, stage),
  photoZoom: ({ view, factor, point, fitted, stage }) => zoomAt(view, factor, point, fitted, stage),
  photoPan: ({ view, dx, dy, fitted, stage }) => panBy(view, dx, dy, fitted, stage),
  photoClamp: ({ view, fitted, stage }) => clampView(view, fitted, stage),
  distanceParts: ({ meters, system }) => distanceParts(meters, system),
  distanceBandParts: ({ meters, system }) => distanceBandParts(meters, system),
  totalDistanceParts: ({ meters, system }) => totalDistanceParts(meters, system),
  durationParts: ({ seconds }) => durationParts(seconds),
  editRouteFold: ({ base, ops }) => foldEdit(base ?? null, ops),
  editRouteApply: ({ points, edit }) => applyEdit(points, edit),
  editRouteChop: ({ visible, lo, hi }) => chopOp(visible, lo, hi),
  editRouteBridge: ({ visible, lo, hi }) => bridgeOp(visible, lo, hi),
  editRouteBreak: ({ visible, stretches, lo, hi }) => breakOp(visible, stretches, lo, hi),
  editRouteStretches: ({ points, stretches, edit }) => applyEditStretched(points, stretches, edit).starts,
  editRouteStep: ({ visible, stretches, smooth, pos, dir, min, max }) =>
    stepKnob(visible, stretches ?? [0], smooth, pos, dir, min ?? 0, max ?? visible.length - 1),
  editRouteNearest: ({ visible, stretches, smooth, lon, lat }) => nearestKnob(visible, stretches ?? [0], smooth, lon, lat),
  editRouteTapKnob: ({ lo, hi, index }) => tapKnob(lo, hi, index),
  editRouteTool: ({ tool, visible, stretches, recorded, lo, hi, at, place, moveTo, splitAt }) =>
    toolOutcome({ tool, visible, starts: stretches ?? [0], recorded: recorded ?? [], lo: lo ?? 0, hi: hi ?? 0, at: at ?? 0, place: place ?? null, moveTo: moveTo ?? null, splitAt: splitAt ?? null }),
  editRouteSplitPoint: ({ ops }) => splitPoint(ops),
  editRouteMove: ({ t, lon, lat }) => moveOp(t, lon, lat),
  editRouteDistances: ({ points, stretches }) => cumulativeDistances(points, stretches ?? [0]),
  layerInsertion: ({ current, order, id, own, fallback }) => insertionPoint(current, order, id, new Set(own), fallback ?? undefined) ?? null,
  layerLift: ({ current, id, own }) => needsLift(current, id, new Set(own)),
  panelState: ({ tracks, state, event }) => {
    const selection = {
      checked: new Set(state.checked ?? []),
      focused: state.focused ?? null,
      hidden: new Set(state.hidden ?? []),
      excludedTypes: new Set(state.excludedTypes ?? []),
      distanceFilter: state.distanceFilter ?? null,
    };
    const listed = tracks.filter((a) => passesFilters(a, selection.excludedTypes, selection.distanceFilter));
    // The master checkbox's and Invert's events, as useSelectionActions.ts sends them.
    const sent = {
      checkAll: () => ({ type: 'checkedSet', ids: listed.map((a) => a.id) }),
      checksCleared: () => ({ type: 'checkedSet', ids: [] }),
      checksInverted: () => ({ type: 'checkedSet', ids: invertedChecks(listed, selection.checked) }),
      typeToggled: () => ({ ...event, tracks: tracks }),
      distanceSet: () => ({ ...event, tracks: tracks }),
    }[event.type]?.() ?? event;
    const next = mapSessionReducer({ ...initialSession(null), selection }, sent).selection;
    return {
      checked: sorted(next.checked),
      focused: next.focused,
      hidden: sorted(next.hidden),
      excludedTypes: sorted(next.excludedTypes),
      distanceFilter: next.distanceFilter,
    };
  },
  webSession: ({ state, event }) => {
    const start = {
      ...initialSession(state.tripId ?? null),
      dates: { after: state.dates?.after ?? null, before: state.dates?.before ?? null },
      area: state.area ?? null,
      selection: { ...emptySelection(), checked: new Set(state.checked ?? []), hidden: new Set(state.hidden ?? []), excludedTypes: new Set(state.excludedTypes ?? []) },
    };
    const next = mapSessionReducer(start, event);
    return {
      dates: next.dates,
      area: next.area,
      ...(next.tripId !== null && { tripId: next.tripId }),
      checked: sorted(next.selection.checked),
      hidden: sorted(next.selection.hidden),
      excludedTypes: sorted(next.selection.excludedTypes),
      flyRequest: next.flyRequest,
    };
  },
};
