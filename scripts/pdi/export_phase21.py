from pathlib import Path
import json
import xml.etree.ElementTree as ET
from xml.sax.saxutils import escape
import sys
import tempfile


def export(run, csv_file):
    """Prepare standalone Spoon copies from the first Phase 21 round."""
    source = csv_file.resolve(strict=True)
    ddl = Path("pentaho/example/postgres/customers.sql").read_text(encoding="utf8")
    folder = Path(tempfile.mkdtemp(prefix="spoon-", dir=run))
    statements = ["BEGIN;"]
    for i, mode in enumerate(("rewrite_1000", "rewrite_10000", "buffered"), 1):
        filename = f"{mode}_{i}.ktr"
        old = f"bench_{mode}_{i}"
        table = f"ferron_p21_{mode}"
        xml = (run / filename).read_text(encoding="utf8")
        if xml.count(old) != 1 or xml.count("${FERRON_CUSTOMERS_CSV}") != 1:
            raise ValueError(f"Unexpected template in {filename}")
        xml = xml.replace(old, table).replace("${FERRON_CUSTOMERS_CSV}", escape(source.as_posix()))
        root = ET.fromstring(xml)
        cfg = json.loads(root.findtext("step[type='FerronInput']/config_json"))
        if cfg["chunkSize"] != 650 or cfg["csvOptions"]["chunkSize"] != 650:
            raise ValueError("Expected 650-row input batches")
        if root.findtext("connection/password") != "${FERRON_PG_PASSWORD}":
            raise ValueError("Expected a connection variable")
        if mode != "buffered":
            output = root.find("step[type='TableOutput']")
            if (output.findtext("table") != table or output.findtext("schema") != "public"
                    or output.findtext("truncate") != "N" or output.findtext("commit") != mode.split("_")[1]):
                raise ValueError("Unexpected Table output settings")
        elif f"COPY public.{table} " not in xml:
            raise ValueError("Unexpected COPY destination")
        title = root.findtext("info/name")
        xml = xml.replace(f"<name>{title}</name>", f"<name>Ferron P21 {mode}</name>", 1)
        (folder / f"{i:02}-{mode}.ktr").write_text(xml, encoding="utf8")
        statements.append(ddl.replace("ferron_customers_stage", table))
    statements.append("COMMIT;")
    (folder / "00-setup.sql").write_text("\n".join(statements), encoding="utf8")
    return folder


if __name__ == "__main__":
    print(export(Path(sys.argv[1]), Path(sys.argv[2])))

