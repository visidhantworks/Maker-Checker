package com.lcode.makerchecker.service;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("dev & !prod & !production")
@Transactional
public class DemoDeviceService {
    private final JdbcTemplate jdbc;
    private final TrustedContextTransactionService context;
    public DemoDeviceService(JdbcTemplate jdbc,TrustedContextTransactionService context) {
        this.jdbc=jdbc; this.context=context;
    }
    public List<Map<String,Object>> list(long session,String token) {
        return trusted(session,token,()->jdbc.queryForList("""
                SELECT DEVICE_ID,ACTIVE_FLAG FROM MC_DEVICE
                WHERE USER_ID=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID')
                AND ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID'))
                ORDER BY CREATED_AT DESC FETCH FIRST 20 ROWS ONLY
                """));
    }
    public void register(long session,String token,String device,boolean active) {
        if (device==null || !device.matches("[a-fA-F0-9-]{36}")) throw new IllegalArgumentException("Invalid device ID");
        trusted(session,token,()-> {
            // Serialize on identity, not session: the user may have several channels.
            jdbc.queryForObject("SELECT USER_ID FROM APP_USER WHERE USER_ID=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID') FOR UPDATE NOWAIT",String.class);
            if (active) jdbc.update("""
                    UPDATE MC_DEVICE SET ACTIVE_FLAG='N' WHERE DEVICE_ID<>?
                    AND USER_ID=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID')
                    AND ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID'))
                    """,device);
            int changed=jdbc.update("""
                    UPDATE MC_DEVICE SET ACTIVE_FLAG=? WHERE DEVICE_ID=?
                    AND USER_ID=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID')
                    AND ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID'))
                    """,active?"Y":"N",device);
            if (changed==0 && active) {
                Integer count=jdbc.queryForObject("""
                        SELECT COUNT(*) FROM MC_DEVICE WHERE USER_ID=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID')
                        AND ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID'))
                        """,Integer.class);
                if (count!=null && count>=20) throw new IllegalStateException("Demo device limit reached");
                jdbc.update("""
                        INSERT INTO MC_DEVICE (USER_ID,ENTITY_ID,DEVICE_ID)
                        VALUES (SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID'),TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID')),?)
                        """,device);
            }
            return true;
        });
    }
    public List<Map<String,Object>> receipts(long session,String token) {
        return trusted(session,token,()->jdbc.queryForList("""
                SELECT R.DEVICE_ID,R.DELIVERED_AT,R.ADAPTER,N.AUTH_ID,N.EVENT_TYPE,N.MESSAGE_TEXT
                FROM MC_DEMO_PUSH_RECEIPT R JOIN NOTIFICATION N ON N.NOTIFICATION_ID=R.NOTIFICATION_ID
                JOIN CORPAUTH A ON A.AUTH_ID=N.AUTH_ID JOIN CORPORATE_ACCOUNT C ON C.ACCOUNT_ID=A.ACCOUNT_ID
                WHERE N.RECIPIENT_ID=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID')
                AND C.ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID'))
                ORDER BY R.DELIVERED_AT DESC FETCH FIRST 100 ROWS ONLY
                """));
    }
    private <T> T trusted(long session,String token,Supplier<T> action) {
        try { context.establish(session,token); return action.get(); }
        finally { context.clear(); }
    }
}
