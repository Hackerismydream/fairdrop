package com.fairdrop.cs.infrastructure.acp;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fairdrop.ai.application.*;
import com.fairdrop.ai.domain.LlmFeature;
import com.fairdrop.common.*;
import com.fairdrop.cs.application.*;
import com.fairdrop.cs.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.web.context.WebServerInitializedEvent;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.*;
import java.time.*;
import java.util.*;

class AgentGenerationTest {
    @TempDir Path dir;
    final CsRepository repo = mock(CsRepository.class);
    final CsSession user =
            new CsSession(
                    1,
                    "CSfixture",
                    101,
                    "ACTIVE",
                    null,
                    null,
                    0,
                    "IDLE",
                    null,
                    null,
                    null,
                    null,
                    null);
    AgentPool pool;
    Path observations;
    CsProperties cfg;

    void setup(int capacity) throws Exception {
        observations = dir.resolve("observations");
        var peer = dir.resolve("peer.py");
        Files.writeString(
                peer,
                """
import fcntl,json,sys,time,pathlib
out=pathlib.Path(sys.argv[1])
live=set()
seq=0
leases={}
def note(s):
    with out.open('a') as f: print(s,file=f)
note('start')
for line in sys.stdin:
    req=json.loads(line)
    op=req['method']
    if op=='initialize':
        result={'agentCapabilities':{'sessionCapabilities':{'resume':{},'close':{}}}}
    elif op in ('session/new','session/resume'):
        seq+=1
        if out.with_suffix('.delay').exists():
            while not out.with_suffix('.release').exists(): time.sleep(.01)
        sid=req['params'].get('sessionId', 'session-'+str(seq))
        lease=(out.parent/('lease-'+sid)).open('a')
        leases[sid]=lease
        fcntl.flock(lease,fcntl.LOCK_EX|fcntl.LOCK_NB)
        live.add(sid)
        note('new live='+str(len(live)))
        result={'sessionId':sid}
    elif op=='session/close':
        live.discard(req['params']['sessionId'])
        leases.pop(req['params']['sessionId']).close()
        note('close live='+str(len(live)))
        result={}
    elif op=='session/prompt':
        result={'stopReason':'end_turn'}
    elif op=='session/cancel': continue
    print(json.dumps({'jsonrpc':'2.0','id':req['id'],'result':result}),flush=True)
""");
        var env =
                new MockEnvironment()
                        .withProperty("fairdrop.cs.enabled", "true")
                        .withProperty("fairdrop.cs.agent.work-dir", dir.resolve("home").toString())
                        .withProperty("fairdrop.cs.agent.processes", "1")
                        .withProperty(
                                "fairdrop.cs.agent.max-sessions-per-process",
                                String.valueOf(capacity))
                        .withProperty("fairdrop.cs.agent.resume-timeout", "400ms")
                        .withProperty("fairdrop.cs.agent.restart-backoff-max", "1s")
                        .withProperty("fairdrop.cs.agent.command[0]", "/usr/bin/python3")
                        .withProperty("fairdrop.cs.agent.command[1]", peer.toString())
                        .withProperty("fairdrop.cs.agent.command[2]", observations.toString());
        cfg = Binder.get(env).bind("fairdrop.cs", CsProperties.class).get();
        var db = mock(DataSourceProperties.class);
        when(db.determineUrl()).thenReturn("jdbc:mysql://127.0.0.1:3306/synthetic");
        when(db.determineUsername()).thenReturn("fixture");
        when(db.determinePassword()).thenReturn("fixture");
        var turns = mock(ObjectProvider.class);
        when(turns.getObject()).thenReturn(mock(CsTurnService.class));
        var auth = mock(InternalCredential.class);
        when(auth.childToken()).thenReturn("fixture");
        var ai = mock(AiProperties.class, RETURNS_DEEP_STUBS);
        when(ai.features().get(LlmFeature.CS_AGENT).deadline()).thenReturn(Duration.ofSeconds(1));
        pool =
                new AgentPool(
                        cfg,
                        mock(InternalPort.class),
                        auth,
                        repo,
                        turns,
                        db,
                        new ObjectMapper(),
                        ai,
                        mock(ObjectProvider.class));
        when(repo.attached(anyLong(), anyString())).thenReturn(true);
        pool.start(mock(WebServerInitializedEvent.class, RETURNS_DEEP_STUBS));
        await().atMost(Duration.ofSeconds(6))
                .until(() -> pool.slots().get(0).status().equals("UP"));
    }

    @AfterEach
    void close() {
        if (pool != null) pool.shutdown();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void delayedNewOrResumeOwnsCapacityUntilActualClose(boolean resume) throws Exception {
        setup(1);
        var s =
                resume
                        ? new CsSession(
                                1,
                                "CSfixture",
                                101,
                                "ACTIVE",
                                null,
                                "stored",
                                2,
                                "IDLE",
                                null,
                                null,
                                null,
                                null,
                                null)
                        : user;
        Files.createFile(dir.resolve("observations.delay"));
        var sessions = mock(CsSessionService.class);
        when(repo.replay(anyLong(), anyString())).thenReturn(null);
        when(sessions.mine(s.userId(), s.sessionNo())).thenReturn(s);
        var turn =
                new CsTurnService(
                        sessions,
                        repo,
                        cfg,
                        pool,
                        mock(AiCallQueryService.class),
                        mock(CsActionService.class),
                        new ObjectMapper(),
                        mock(org.springframework.transaction.support.TransactionTemplate.class));
        for (int retry = 0; retry < 2; retry++) {
            var exc =
                    assertThrows(
                            BizException.class,
                            () -> turn.send(s.userId(), s.sessionNo(), "same-fixture-id", "本人订单"));
            assertEquals("SERVICE_BUSY", exc.code());
        }
        verify(repo, never()).claim(anyLong(), anyInt());
        verify(repo, never())
                .message(anyLong(), anyInt(), any(), any(), any(), any(), any(), any());
        Files.createFile(dir.resolve("observations.release"));
        await().atMost(Duration.ofSeconds(5)).until(() -> pool.slots().get(0).sessions() == 0);
        assertEquals("end_turn", pool.prompt(pool.attach(s), "本人订单", e -> {}).get());
        pool.releaseClaim(s);
        assertEquals(
                List.of("start", "new live=1", "close live=0", "new live=1", "close live=0"),
                Files.readAllLines(observations));
    }

    @Test
    void revokeFailureCannotKeepSlotDownOrRevokeReplacement() throws Exception {
        setup(1);
        var previous = pool.attach(user);
        var hashes = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(repo).token(eq(1L), hashes.capture());
        var oldHash = hashes.getValue();
        doThrow(new CannotGetJdbcConnectionException("fixture"))
                .doNothing()
                .when(repo)
                .revoke(1, oldHash);
        assertTrue(pool.expire(previous));
        pool.recycle(previous);
        await().atMost(Duration.ofSeconds(6))
                .until(
                        () ->
                                pool.slots().get(0).restarts() >= 1
                                        && pool.slots().get(0).status().equals("UP"));
        var next = pool.attach(user);
        verify(repo, times(2)).token(eq(1L), hashes.capture());
        var newHash = hashes.getValue();
        assertNotEquals(oldHash, newHash);
        verify(repo, timeout(3000).times(2)).revoke(1, oldHash);
        verify(repo, never()).revoke(1, newHash);
        assertFalse(pool.expire(previous));
        pool.recycle(previous);
        assertEquals("end_turn", pool.prompt(next, "本人登记", e -> {}).get());
        pool.releaseClaim(user);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void retirementFixesEachRunningClaimsEndBeforeACompanionTimerCanFire(
            boolean companionAlreadyExpired) throws Exception {
        setup(2);
        var a = pool.attach(user);
        var b =
                pool.attach(
                        new CsSession(
                                2, "CSother", 102, "ACTIVE", null, null, 0, "IDLE", null, null,
                                null, null, null));
        assertTrue(pool.expire(a));
        if (companionAlreadyExpired) assertTrue(pool.expire(b));
        pool.recycle(a);
        assertFalse(pool.expire(b));
        assertEquals(AgentGateway.Claim.End.TIMEOUT, a.end());
        assertEquals(
                companionAlreadyExpired
                        ? AgentGateway.Claim.End.TIMEOUT
                        : AgentGateway.Claim.End.CRASH,
                b.end());
    }
}
