# Lane product-load: status (2026-12-05)

Built: ops command `product-load` (`ProductLoader`, `OpsRunner`), tool `tools/data/build_product_inputs.py`, workflow and script wiring (`ops-run.yml`, `ops-run.sh`, `check_infra.py`), runbook step V7a, D-PRODUCT-LOAD-01.

Tests: `ProductLoaderTest` (create, dry run writes nothing, token, idempotent second run, price change gives a new effective row, inactive zero-price SKU, rejected rows by reason, category never changes), `OpsRunnerTest` (counts only, token), `tools/data/tests/test_build_product_inputs.py`, infra checks for the command list.

Not proved: a run in the final account; the lighter box factor (see the decision); SKU codes with a space are rejected by the database pattern.
