package com.sync.api.service;

import com.sync.core.entity.TestSuite;
import com.sync.core.entity.TestSuiteScript;
import com.sync.core.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TestSuiteServiceCrudTest {

    @Mock TestSuiteRepository       suiteRepo;
    @Mock TestSuiteScriptRepository suiteScriptRepo;
    @Mock SuiteRunRepository        suiteRunRepo;
    @Mock SuiteDeviceRunRepository  deviceRunRepo;
    @Mock ReplayRunRepository       runRepo;
    @Mock ReplayService             replayService;

    TestSuiteService service;

    @BeforeEach
    void setUp() {
        service = new TestSuiteService(suiteRepo, suiteScriptRepo, suiteRunRepo,
                deviceRunRepo, runRepo, replayService);
        lenient().when(suiteRepo.save(any())).thenAnswer(inv -> {
            TestSuite s = inv.getArgument(0);
            if (s.getId() == null) s.setId(1L);
            return s;
        });
    }

    @Test
    void createSuite_savesOrderedScripts() {
        service.createSuite("回归集", List.of(10L, 11L, 12L));

        ArgumentCaptor<TestSuiteScript> cap = ArgumentCaptor.forClass(TestSuiteScript.class);
        verify(suiteScriptRepo, times(3)).save(cap.capture());
        List<TestSuiteScript> saved = cap.getAllValues();
        assertEquals(10L, saved.get(0).getScriptId());
        assertEquals(0,   saved.get(0).getSeqOrder());
        assertEquals(12L, saved.get(2).getScriptId());
        assertEquals(2,   saved.get(2).getSeqOrder());
    }

    @Test
    void updateSuite_clearsAndRebuilds() {
        TestSuite existing = new TestSuite();
        existing.setId(1L);
        existing.setName("旧名");
        when(suiteRepo.findById(1L)).thenReturn(Optional.of(existing));

        TestSuite result = service.updateSuite(1L, "新名", List.of(20L, 21L));

        assertEquals("新名", result.getName());
        verify(suiteScriptRepo).deleteBySuiteId(1L);
        verify(suiteScriptRepo, times(2)).save(any());
    }

    @Test
    void deleteSuite_removesScriptsThenSuite() {
        service.deleteSuite(1L);
        verify(suiteScriptRepo).deleteBySuiteId(1L);
        verify(suiteRepo).deleteById(1L);
    }

    @Test
    void scriptIdsOf_returnsOrdered() {
        TestSuiteScript a = new TestSuiteScript(); a.setScriptId(20L); a.setSeqOrder(0);
        TestSuiteScript b = new TestSuiteScript(); b.setScriptId(21L); b.setSeqOrder(1);
        when(suiteScriptRepo.findBySuiteIdOrderBySeqOrder(1L)).thenReturn(List.of(a, b));

        assertEquals(List.of(20L, 21L), service.scriptIdsOf(1L));
    }
}
