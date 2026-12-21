import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import org.pentaho.di.core.KettleEnvironment;
import org.pentaho.di.core.plugins.*;
import org.pentaho.di.core.row.*;
import org.pentaho.di.core.xml.XMLHandler;
import org.pentaho.di.trans.*;
import org.pentaho.di.trans.step.*;
import org.pentaho.di.trans.steps.dummytrans.DummyTransMeta;
import org.pentaho.metastore.api.IMetaStore;

public class Smoke {
    static String mode;
    public static void main(String[] args) {
        try {
            KettleEnvironment.init();
            Path dir = Paths.get(args[0]);
            for (String option : new String[]{"", "<binary>Y</binary>"}) {
                mode = option;
                run(dir, false, false);
                run(dir, true, false);
                run(dir, false, true);
                numbers(dir);
                dates(dir, false);
                dates(dir, true);
                example(false);
                example(true);
            }
            System.out.println("Ferron PDI integration passed");
            System.exit(0);
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(1);
        }
    }

    static void numbers(Path dir) throws Exception {
        String cfg = "{\"schema\":{\"entityName\":\"Amounts\",\"primaryKeys\":[\"id\"],\"columns\":["
                + "{\"propertyName\":\"id\",\"dataType\":\"integer\",\"nullable\":false,"
                + "\"isPrimaryKey\":true,\"isGenerated\":false,\"updatable\":false},"
                + "{\"propertyName\":\"units\",\"dataType\":\"integer\",\"format\":\"#,##0\","
                + "\"nullable\":true,\"isPrimaryKey\":false,\"isGenerated\":false,\"updatable\":true},"
                + "{\"propertyName\":\"label\",\"dataType\":\"string\",\"format\":\"UPPER\","
                + "\"nullable\":true,\"isPrimaryKey\":false,\"isGenerated\":false,\"updatable\":true},"
                + "{\"propertyName\":\"rate\",\"dataType\":\"Number\",\"format\":\"#####.###%\","
                + "\"nullable\":true,\"isPrimaryKey\":false,\"isGenerated\":false,\"updatable\":true},"
                + "{\"propertyName\":\"cost\",\"dataType\":\"BigNumber\",\"format\":\"$#,##0.00;($#,##0.00)\","
                + "\"nullable\":true,\"isPrimaryKey\":false,\"isGenerated\":false,\"updatable\":true}]},\"chunkSize\":2}";
        Files.write(dir.resolve("numbers.csv"), Arrays.asList("id,units,label,rate,cost",
                "1,\"1,234\",abc,12.5%,\"($9,007,199,254,740,993.07)\"", "2,,,,", "3,1,x,25,$1.00", "5,1.2,x,25%,$1.00", "4,2,x,25%,\"$12,34.56\""), UTF_8);
        String template = new String(Files.readAllBytes(Paths.get("pentaho/example/FerronDemo.ktr")), UTF_8);
        Path file = dir.resolve("numbers.ktr");
        Files.write(file, template.replace("<csv_path>", mode + "<csv_path>").replace("customers.csv", "numbers.csv")
                .replaceFirst("(?s)<config_json>.*?</config_json>", java.util.regex.Matcher.quoteReplacement(
                        XMLHandler.addTagValue("config_json", cfg))).getBytes(UTF_8));
        TransMeta meta = new TransMeta(file.toString());
        RowMetaInterface layout = meta.getStepFields("Ferron CSV Input");
        if (layout.getValueMeta(1).getType() != ValueMetaInterface.TYPE_INTEGER ||
                layout.getValueMeta(3).getType() != ValueMetaInterface.TYPE_NUMBER ||
                layout.getValueMeta(4).getType() != ValueMetaInterface.TYPE_BIGNUMBER ||
                !"$#,##0.00;($#,##0.00)".equals(layout.getValueMeta(4).getConversionMask()))
            throw new AssertionError("Numeric metadata");
        Trans trans = new Trans(meta);
        trans.prepareExecution(null);
        List<Object[]> rows = new ArrayList<>();
        trans.findRunThread("Valid rows").addRowListener(new RowAdapter() {
            public void rowReadEvent(RowMetaInterface fields, Object[] row) { rows.add(row); }
        });
        trans.startThreads();
        trans.waitUntilFinished();
        if (trans.getErrors() != 0 || trans.findRunThread("Ferron CSV Input").getLinesRejected() != 3 ||
                !Long.valueOf(1234).equals(rows.get(0)[1]) || !"ABC".equals(rows.get(0)[2]) ||
                rows.size() != 2 || !Double.valueOf(0.125).equals(rows.get(0)[3]) ||
                !new java.math.BigDecimal("-9007199254740993.07").equals(rows.get(0)[4]) ||
                rows.get(1)[1] != null || rows.get(1)[3] != null || rows.get(1)[4] != null) throw new AssertionError("Numeric conversion");
        System.out.println("Number and BigNumber integration passed");
    }

    static void dates(Path dir, boolean strict) throws Exception {
        String[] formats = {"yyyy-MM-dd", "dd/MM/yyyy", "MM/dd/yyyy",
                "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd'T'HH:mm:ss", null};
        StringBuilder config = new StringBuilder("{\"schema\":{\"entityName\":\"Dates\",\"primaryKeys\":[\"id\"],"
                + "\"columns\":[{\"propertyName\":\"id\",\"dataType\":\"integer\",\"nullable\":false,"
                + "\"isPrimaryKey\":true,\"isGenerated\":false,\"updatable\":false}");
        for (int i = 0; i < formats.length; i++) {
            config.append(",{\"propertyName\":\"d").append(i).append("\",\"dataType\":\"date\","
                    + "\"nullable\":true,\"isPrimaryKey\":false,\"isGenerated\":false,\"updatable\":true");
            if (formats[i] != null) config.append(",\"format\":\"").append(formats[i]).append("\"");
            config.append("}");
        }
        config.append("]},\"chunkSize\":2}");
        Path csv = dir.resolve("dates.csv");
        String valid = "1,2024-02-29,29/02/2024,02/29/2024,2024-02-29 13:14:15,2024-02-29T13:14:15,original";
        Files.write(csv, Arrays.asList("id,d0,d1,d2,d3,d4,d5", valid, "2,,,,,,text",
                "3,2025-02-29,,,,,bad", "4,,02/29/2024,,,,bad", "5,,,,2024-01-01 24:00:00,,bad",
                "6,2024-02-29abc,,,,,bad", "7" + valid.substring(1)), UTF_8);
        String template = new String(Files.readAllBytes(Paths.get("pentaho/example/FerronDemo.ktr")), UTF_8);
        Path file = dir.resolve("dates.ktr");
        Files.write(file, template.replace("<csv_path>", mode + "<csv_path>").replace("customers.csv", "dates.csv")
                .replaceFirst("(?s)<config_json>.*?</config_json>", XMLHandler.addTagValue("config_json", config.toString()))
                .replace("<fail_on_reject>N", strict ? "<fail_on_reject>Y" : "<fail_on_reject>N").getBytes(UTF_8));
        TransMeta meta = new TransMeta(file.toString());
        RowMetaInterface layout = meta.getStepFields("Ferron CSV Input");
        for (int i = 0; i < formats.length; i++) {
            ValueMetaInterface field = layout.getValueMeta(i + 1);
            if (formats[i] == null ? field.getType() != ValueMetaInterface.TYPE_STRING :
                    field.getType() != ValueMetaInterface.TYPE_DATE || !formats[i].equals(field.getConversionMask()))
                throw new AssertionError(field);
        }
        Trans trans = new Trans(meta);
        trans.prepareExecution(null);
        List<Object[]> rows = new ArrayList<>();
        trans.findRunThread("Valid rows").addRowListener(new RowAdapter() {
            public void rowReadEvent(RowMetaInterface fields, Object[] row) { rows.add(row); }
        });
        trans.startThreads();
        trans.waitUntilFinished();
        if (trans.findRunThread("Ferron CSV Input").getLinesRejected() != 4 ||
                (trans.getErrors() != 0) != strict) throw new AssertionError("Date rejection policy");
        if (strict) return;
        if (rows.size() != 3 || !"original".equals(rows.get(0)[6])) throw new AssertionError("Legacy string");
        for (int i = 1; i <= 5; i++) {
            Object value = rows.get(0)[i];
            if (value == rows.get(2)[i] || !Objects.equals(value, rows.get(2)[i]))
                throw new AssertionError("Repeated dates must be equal but independent");
            String expected = i <= 3 ? "2024-02-29 00:00:00" : "2024-02-29 13:14:15";
            if (!(value instanceof Date) || !expected.equals(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss")
                    .format(value)) || rows.get(1)[i] != null) throw new AssertionError("Column " + i);
        }
        System.out.println("Date formats and legacy string passed");
    }

    static void example(boolean cancel) throws Exception {
        TransMeta meta = new TransMeta(Paths.get("pentaho/example/FerronDemo.ktr").toAbsolutePath().toString());
        StepMetaInterface reader = meta.getStep(0).getStepMetaInterface();
        reader.loadXML(XMLHandler.loadXMLString("<step>" + reader.getXML().replace("<binary>N</binary>", mode)
                + "</step>").getDocumentElement(), new ArrayList<>(), (IMetaStore)null);
        RowMetaInterface layout = meta.getStepFields("Ferron CSV Input");
        if (layout.size() != 9 || layout.indexOfValue("_ferron_chunk_id") != 4)
            throw new AssertionError(layout);
        Trans trans = new Trans(meta);
        trans.prepareExecution(null);
        List<Object[]> rows = new ArrayList<>();
        if (cancel) {
            trans.findRunThread("Ferron CSV Input").addRowListener(new RowAdapter() {
                public void rowWrittenEvent(RowMetaInterface fields, Object[] row) { trans.stopAll(); }
            });
        }
        trans.findRunThread("Valid rows").addRowListener(new RowAdapter() {
            public void rowReadEvent(RowMetaInterface fields, Object[] row) { rows.add(row); }
        });
        trans.startThreads();
        trans.waitUntilFinished();
        if (cancel) {
            if (rows.size() > 1 || trans.getErrors() > 0) throw new AssertionError("Cancellation failed");
            return;
        }
        if (trans.findRunThread("Ferron CSV Input").getLinesRejected() != 2) throw new AssertionError("Rejections");
        if (trans.getErrors() != 0 || rows.size() != 5) throw new AssertionError("Example failed: " + rows.size());
        for (int i = 0; i < rows.size(); i++) {
            Object[] row = rows.get(i);
            if (!Long.valueOf(i + 1).equals(row[0]) || !(row[2] instanceof Double) ||
                    !Boolean.TRUE.equals(row[3]) || !("chunk-" + (1 + i / 2)).equals(row[4]) ||
                    !"API".equals(row[6])) throw new AssertionError(Arrays.toString(row));
        }
    }

    static void run(Path dir, boolean strict, boolean missing) throws Exception {
        PluginRegistry registry = PluginRegistry.getInstance();
        PluginInterface plugin = registry.findPluginWithId(StepPluginType.class, "FerronInput");
        if (plugin == null) throw new AssertionError("Plugin not registered");
        StepMetaInterface input = registry.loadClass(plugin, StepMetaInterface.class);
        System.out.println("Registered: " + plugin.getCategory() + " / " + plugin.getName()
                + " at " + input.getClass().getProtectionDomain().getCodeSource().getLocation());
        input.getClass().getClassLoader().loadClass(input.getDialogClassName());
        String config = new String(Files.readAllBytes(Paths.get("tests/contract/config.json")), UTF_8)
                .replace("\"chunkSize\": 2", "\"chunkSize\": 1");
        String path = missing ? "missing.csv" : Paths.get("tests/contract/input.csv").toAbsolutePath().toString();
        input.loadXML(XMLHandler.loadXMLString("<step>" + XMLHandler.addTagValue("csv_path", path)
                + XMLHandler.addTagValue("config_json", config) + XMLHandler.addTagValue("fail_on_reject", strict)
                + mode + (!strict && !missing ? "<prefetch>Y</prefetch><profile>Y</profile>" : "")
                + "</step>").getDocumentElement(), new ArrayList<>(), (IMetaStore)null);
        TransMeta meta = new TransMeta();
        meta.setName("Ferron test");
        StepMeta source = new StepMeta("FerronInput", "Read", input);
        StepMeta sink = new StepMeta("Dummy", "Sink", new DummyTransMeta());
        source.setDraw(true);
        sink.setDraw(true);
        source.setLocation(96,96);
        sink.setLocation(320,96);
        meta.addStep(source);
        meta.addStep(sink);
        meta.addTransHop(new TransHopMeta(source, sink));
        Path ktr = dir.resolve("test.ktr");
        Files.write(ktr, meta.getXML().getBytes(UTF_8));
        Trans trans = new Trans(new TransMeta(ktr.toString()));
        trans.prepareExecution(null);
        List<Object[]> rows = new ArrayList<>();
        trans.findRunThread("Sink").addRowListener(new RowAdapter() {
            public void rowReadEvent(RowMetaInterface fields, Object[] row) {
                rows.add(row);
            }
        });
        trans.startThreads();
        trans.waitUntilFinished();
        if (strict || missing) {
            if (trans.getErrors() == 0) throw new AssertionError("Expected transformation failure");
            return;
        }
        if (trans.getErrors() != 0 || rows.size() != 2) throw new AssertionError("Output rows: " + rows.size());
        if (!Arrays.equals(rows.get(0), new Object[]{1L,"José","","chunk-1",1L,"INSERT",2L,null})
                || !Arrays.equals(rows.get(1), new Object[]{2L,"Lin, Ana","東京","chunk-2",2L,"INSERT",3L,null}))
            throw new AssertionError(Arrays.deepToString(rows.toArray()));
    }
}
