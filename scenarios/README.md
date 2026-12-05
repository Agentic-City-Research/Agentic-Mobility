# Simulation scenarios

[Scenario guide](../docs/guides/scenarios-and-data.md) · [Source and license](../THIRD_PARTY.md)

| Path | Purpose |
| --- | --- |
| [`SiouxFalls-public/config.xml`](SiouxFalls-public/config.xml) | Default public MATSim scenario. |
| [`SiouxFalls-public/config-social-tolls-pct10.xml`](SiouxFalls-public/config-social-tolls-pct10.xml) | Scenario configuration used by the social-toll submission preset. |
| [`SiouxFalls-public/fixed-tolls/`](SiouxFalls-public/fixed-tolls/README.md) | Fixed link-entry prices and a recorded policy snapshot. |
| [`Sioux Falls 2014/`](Sioux%20Falls%202014/) | Upstream-derived network, facilities, populations, and original configuration reference. |

The source folder retains the spelling and spaces used by the upstream distribution. Quote its paths in shell commands. Both public XML configurations specify the doubled `200pct` population used by `--demand 200`. `--demand 100` selects the restored population. The `.xml.orig` file records the source scenario configuration for provenance.
