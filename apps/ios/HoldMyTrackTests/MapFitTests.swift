import HoldMyTrackCore
import MapLibre
import Testing
import UIKit

/// The zoom cap's box (MapFraming.capBox) as MapLibre fits it.
@MainActor
struct MapFitTests {
    @Test(arguments: [0.0, 45, 90, 200])
    func theCapsBoxLandsAtTheCapOnAMapTurnedAnyWay(bearing: Double) {
        let map = MLNMapView(frame: CGRect(x: 0, y: 0, width: 400, height: 800))
        map.automaticallyAdjustsContentInset = false
        map.setCenter(CLLocationCoordinate2D(latitude: 41.4, longitude: -81.9), zoomLevel: 10, direction: bearing, animated: false)
        let padding = UIEdgeInsets(top: 150, left: 50, bottom: 250, right: 50)
        let box = MapFraming.capBox(about: [-81.9, 41.4, -81.9, 41.4], width: 300, height: 400, bearing: bearing, maxZoom: 15)
        map.setVisibleCoordinateBounds(MLNCoordinateBounds(sw: CLLocationCoordinate2D(latitude: box[1], longitude: box[0]),
                                                           ne: CLLocationCoordinate2D(latitude: box[3], longitude: box[2])),
                                       edgePadding: padding, animated: false, completionHandler: nil)
        #expect(abs(map.zoomLevel - 15) < 0.02, "zoom \(map.zoomLevel) at bearing \(map.direction)")
    }
}
