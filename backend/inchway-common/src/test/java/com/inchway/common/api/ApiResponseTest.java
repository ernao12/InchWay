package com.inchway.common.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ApiResponseTest {

    @Test
    void okCarriesDataAndTraceId() {
        ApiResponse<String> r = ApiResponse.ok("x", "t1");
        assertEquals("00000", r.code());
        assertEquals("x", r.data());
        assertEquals("t1", r.traceId());
        assertTrue(r.isSuccess());
    }

    @Test
    void failUsesDefaultMessageWhenBlank() {
        ApiResponse<Object> r = ApiResponse.fail(ErrorCode.NOT_FOUND, " ", "t2");
        assertEquals("A0404", r.code());
        assertEquals("资源不存在", r.message());
        assertNull(r.data());
        assertFalse(r.isSuccess());
    }

    @Test
    void errorCodesAreUniqueAndFollowPrefixes() {
        List<String> seen = new ArrayList<>();
        for (ErrorCode e : ErrorCode.values()) {
            assertFalse(seen.contains(e.code()), "重复的错误码 " + e.code());
            seen.add(e.code());
            assertTrue(e == ErrorCode.SUCCESS || e.code().matches("[ABC]\\d{4}"), e.code());
        }
    }

    @Test
    void pageResultCopiesRecords() {
        List<Integer> src = new ArrayList<>(List.of(1, 2));
        PageResult<Integer> page = new PageResult<>(src, 10);
        src.add(3);
        assertEquals(2, page.records().size());
        assertThrows(IllegalArgumentException.class, () -> new PageResult<>(List.of(), -1));
    }

    @Test
    void bizExceptionKeepsCode() {
        BizException e = new BizException(ErrorCode.PARAM_INVALID, "坐标超出范围");
        assertEquals(ErrorCode.PARAM_INVALID, e.errorCode());
        assertEquals("坐标超出范围", e.getMessage());
    }
}
