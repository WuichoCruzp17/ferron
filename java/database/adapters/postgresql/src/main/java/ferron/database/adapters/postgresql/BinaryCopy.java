package ferron.database.adapters.postgresql;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.sql.Types;
import java.time.LocalDate;

/** Network byte order, one header and trailer per PostgreSQL COPY command. */
final class BinaryCopy extends ByteArrayOutputStream {
    private final DataOutputStream out = new DataOutputStream(this);
    private static final long EPOCH = LocalDate.of(2000, 1, 1).toEpochDay();
    private final int[] types;

    BinaryCopy(int[] types) {
        super(65536);
        this.types = types.clone();
        if (types.length > Short.MAX_VALUE) throw new IllegalArgumentException("Too many fields");
        for (int type : types) {
            switch (type) {
                case Types.CHAR: case Types.VARCHAR: case Types.LONGVARCHAR:
                case Types.SMALLINT: case Types.INTEGER: case Types.BIGINT:
                case Types.DATE: case Types.BOOLEAN: break;
                default: throw new IllegalArgumentException("Unsupported binary COPY type " + type);
            }
        }
    }

    byte[] data() { return buf; }

    void header() throws IOException {
        reset();
        out.writeBytes("PGCOPY\n\377\r\n\0");
        out.writeLong(0);
    }

    void trailer() throws IOException { out.writeShort(-1); }

    void row(Object[] fields) throws IOException {
        if (fields.length != types.length) throw new IllegalArgumentException("Wrong COPY width");
        out.writeShort(types.length);
        for (int i = 0; i < types.length; i++) {
            Object value = fields[i];
            if (value == null) { out.writeInt(-1); continue; }
            switch (types[i]) {
                case Types.SMALLINT:
                    out.writeInt(2);
                    out.writeShort(Short.parseShort(value.toString()));
                    break;
                case Types.INTEGER:
                    out.writeInt(4);
                    out.writeInt(Integer.parseInt(value.toString()));
                    break;
                case Types.BIGINT:
                    out.writeInt(8);
                    out.writeLong(value instanceof Long ? (Long)value : Long.parseLong(value.toString()));
                    break;
                case Types.BOOLEAN:
                    String flag = value.toString();
                    if (!"true".equalsIgnoreCase(flag) && !"false".equalsIgnoreCase(flag))
                        throw new IllegalArgumentException("Expected true or false");
                    out.writeInt(1);
                    out.writeBoolean(Boolean.parseBoolean(flag));
                    break;
                case Types.DATE:
                    LocalDate date = value instanceof java.util.Date
                        ? new java.sql.Date(((java.util.Date)value).getTime()).toLocalDate()
                        : LocalDate.parse(value.toString());
                    out.writeInt(4);
                    out.writeInt(Math.toIntExact(date.toEpochDay() - EPOCH));
                    break;
                default:
                    String s = value.toString();
                    for (int j = 0; j < s.length(); j++) {
                        char ch = s.charAt(j);
                        if (Character.isSurrogate(ch) && (!Character.isHighSurrogate(ch)
                                || ++j == s.length() || !Character.isLowSurrogate(s.charAt(j))))
                            throw new java.nio.charset.MalformedInputException(1);
                    }
                    byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
                    out.writeInt(utf8.length);
                    out.write(utf8);
            }
        }
    }
}
