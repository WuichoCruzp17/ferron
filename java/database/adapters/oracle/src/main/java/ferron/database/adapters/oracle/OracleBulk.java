package ferron.database.adapters.oracle;

import ferron.database.core.*;
import ferron.database.jdbc.WriteSelection;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

public final class OracleBulk implements WriteSelection.BulkProvider<Object> {
    private interface Missing {}
    @Override public boolean automatic() { return false; }
    @Override @SuppressWarnings("unchecked")
    public Class<Object> api() {
        try { return (Class<Object>)Class.forName("oracle.jdbc.OracleConnection",false,getClass().getClassLoader()); }
        catch (ClassNotFoundException absent) { return (Class<Object>)(Class<?>)Missing.class; }
    }

    static String collection(int type) {
        switch(type) {
            case Types.VARCHAR: return "SYS.ODCIVARCHAR2LIST";
            case Types.DECIMAL: case Types.NUMERIC: case Types.SMALLINT:
            case Types.INTEGER: case Types.BIGINT: return "SYS.ODCINUMBERLIST";
            default: return null;
        }
    }

    static String quote(String id) { return "\"" + id.replace("\"","\"\"") + "\""; }

    static String block(WritePlan plan,int[] types) {
        StringBuilder sql=new StringBuilder("DECLARE ");
        StringJoiner fields=new StringJoiner(","), values=new StringJoiner(",");
        for(int i=0;i<types.length;i++) {
            sql.append("a").append(i).append(' ').append(collection(types[i])).append(" := ?; ");
            fields.add(quote(plan.columns.get(i).target));
            values.add("a"+i+"(i)");
        }
        String table=(plan.schema==null?"":quote(plan.schema)+".")+quote(plan.table);
        return sql+"BEGIN FORALL i IN 1..a0.COUNT INSERT INTO "+table+" ("+fields+
                ") VALUES ("+values+"); ? := SQL%ROWCOUNT; END;";
    }

    static Object[] column(List<Object[]> rows,int index,int type,BooleanSupplier cancelled) throws SQLException {
        boolean text=type==Types.VARCHAR;
        Object[] result=text?new String[rows.size()]:new BigDecimal[rows.size()];
        for(int i=0;i<rows.size();i++) {
            if(cancelled.getAsBoolean()) throw new CancellationException();
            Object value=rows.get(i)[index];
            if(value==null) continue;
            if(text) {
                if(!(value instanceof String) || ((String)value).getBytes(java.nio.charset.StandardCharsets.UTF_8).length>4000)
                    throw new SQLException("Invalid VARCHAR2 collection element");
                result[i]=value;
            } else {
                BigDecimal number;
                try { number=value instanceof BigDecimal?(BigDecimal)value:new BigDecimal(value.toString()); }
                catch(NumberFormatException invalid) { throw new SQLException("Invalid NUMBER"); }
                long exponent=(long)number.precision()-number.scale()-1;
                if(number.signum()!=0 && (exponent < -130 || exponent>125 || number.stripTrailingZeros().precision()>38))
                    throw new SQLException("NUMBER out of range","22003");
                result[i]=number;
            }
        }
        return result;
    }

    interface Factory { java.sql.Array create(String name,Object[] values) throws Exception; }

    @Override public WriteStrategy probe(Connection owner,Object driver,WritePlan plan,int[] types,int size)
            throws SQLException {
        if(plan.transaction!=WritePlan.Transaction.WRITER_MANAGED || size>32767) return null;
        for(int type:types) if(collection(type)==null) return null;
        Method create;
        try { create=api().getMethod("createOracleArray",String.class,Object.class); }
        catch(NoSuchMethodException absent) { return null; }
        return new Writer(owner,plan,(name,data)->(java.sql.Array)create.invoke(driver,name,data),types.clone());
    }

    static final class Bindings implements AutoCloseable {
        final List<java.sql.Array> arrays=new ArrayList<>();
        public void close() throws SQLException {
            SQLException error=null;
            for(java.sql.Array a:arrays) {
                try { a.free(); }
                catch(SQLException e) { if(error==null) error=e; else error.addSuppressed(e); }
            }
            if(error!=null) throw error;
        }
    }

    static final class Writer implements WriteStrategy {
        final Connection owner;
        final WritePlan plan;
        final Factory factory;
        final int[] types;
        final String sql;
        Writer(Connection owner,WritePlan plan,Factory factory,int[] types) {
            this.owner=owner;
            this.plan=plan;
            this.factory=factory;
            this.types=types;
            this.sql=block(plan,types);
        }

        @Override public boolean supports(WritePlan candidate) { return candidate==plan; }

        @Override public WriteResult write(WritePlan candidate,List<Object[]> rows,BooleanSupplier cancelled)
                throws WriteFailure {
            int n = rows.size();
            boolean started=false, sent=false, committing=false;
            try {
                if (n>32767 || !supports(candidate) || !owner.getAutoCommit())
                    throw new WriteFailure(WriteFailure.Reason.UNSUPPORTED,new WriteResult(0,0,0,0,n),null);
                if (cancelled.getAsBoolean()) throw new CancellationException();
                if(n==0) return new WriteResult(0,0,0,0,0);
                owner.setAutoCommit(false);
                started=true;
                try (Bindings bindings=new Bindings(); CallableStatement call=owner.prepareCall(sql)) {
                    for(int i=0;i<types.length;i++) {
                        java.sql.Array array=factory.create(collection(types[i]),column(rows,i,types[i],cancelled));
                        bindings.arrays.add(array);
                        call.setArray(i+1,array);
                    }
                    call.registerOutParameter(types.length+1,Types.NUMERIC);
                    if(cancelled.getAsBoolean()) throw new CancellationException();
                    sent=true;
                    call.execute();
                    if(call.getInt(types.length+1)!=n || call.wasNull())
                        throw new SQLException("Unexpected FORALL row count");
                }
                if (cancelled.getAsBoolean()) throw new CancellationException();
                committing=true;
                owner.commit();
            } catch (WriteFailure e) {
                throw e;
            } catch (Exception e) {
                int rolledBack=0;
                if (started) {
                    try {
                        owner.rollback();
                        if (!committing && sent) rolledBack=n;
                        owner.setAutoCommit(true);
                    } catch (SQLException | RuntimeException cleanup) { e.addSuppressed(cleanup); }
                }
                WriteFailure.Reason reason = committing ? WriteFailure.Reason.COMMIT :
                        cancelled.getAsBoolean() || e instanceof CancellationException
                                ? WriteFailure.Reason.CANCELLED : WriteFailure.Reason.WRITE;
                throw new WriteFailure(reason,new WriteResult(0,0,rolledBack,sent?n-rolledBack:0,sent?0:n),e);
            }
            WriteResult result = new WriteResult(n,0,0,0,0);
            try { owner.setAutoCommit(true); }
            catch (SQLException | RuntimeException e) { throw new WriteFailure(WriteFailure.Reason.WRITE,result,e); }
            return result;
        }
    }
}
