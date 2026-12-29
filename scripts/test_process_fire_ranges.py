import json
import math
import unittest
from pathlib import Path

from shapely.geometry import shape

from scripts import process_fire_ranges as pipeline


class FireRangeTest(unittest.TestCase):
    square = [[34, 31], [35, 31], [35, 32], [34, 32], [34, 31]]
    collapsed = [[34, 31], [34, 31.000001], [34.000001, 31], [34, 31]]

    def test_invalid_coordinates_fail_before_rounding(self):
        for position in (
            [math.nan, 0], [0, math.inf], [0, -math.inf], [False, 1], [1, "2"],
            [180.000001, 0], [-181, 0], [0, 90.000001], [0, -91],
        ):
            with self.subTest(position=position), self.assertRaises(ValueError):
                pipeline.normalize_position(position, 5, "point")
        self.assertEqual(pipeline.normalize_position([-180, 90, 100], 5, "point"), [-180, 90])

    def test_collapsed_components_and_holes_are_removed(self):
        geom = {"type": "MultiPolygon", "coordinates": [
            [self.collapsed], [self.square, self.collapsed],
        ]}
        result = pipeline.normalize_geometry(geom, 5, 0)
        self.assertEqual(result["coordinates"], [[self.square]])

    def test_never_drop_an_entire_feature(self):
        for geometry in (
            {"type": "Polygon", "coordinates": [self.collapsed]},
            {"type": "MultiPolygon", "coordinates": [[self.collapsed]]},
            {"type": "Polygon", "coordinates": [[[1, 1], [2, 2], [3, 3], [1, 1]]]},
        ):
            with self.subTest(geometry=geometry), self.assertRaises(ValueError):
                pipeline.normalize_geometry(geometry, 5, 0)

    def test_self_intersection_keeps_both_parts(self):
        geom = {"type": "Polygon", "coordinates": [[[0, 0], [2, 2], [0, 2], [2, 0], [0, 0]]]}
        result = shape(pipeline.normalize_geometry(geom, 5, 0))
        self.assertTrue(result.is_valid)
        self.assertEqual(result.area, 2)

    def test_bundled_geometry_is_valid_and_normalization_is_idempotent(self):
        path = Path(__file__).resolve().parents[1] / pipeline.DEFAULT_OUTPUT
        data = json.loads(path.read_text(encoding="utf-8"))
        features = pipeline.validate_feature_collection(data, pipeline.DEFAULT_MIN_FEATURES)
        for i, feature in enumerate(features):
            with self.subTest(feature=i):
                geometry = feature["geometry"]
                polygon = shape(geometry)
                self.assertTrue(polygon.is_valid)
                self.assertGreater(polygon.area, 0)
                self.assertEqual(
                    pipeline.normalize_geometry(geometry, data["source"]["coordinate_precision"], i),
                    geometry,
                )


if __name__ == "__main__":
    unittest.main()
