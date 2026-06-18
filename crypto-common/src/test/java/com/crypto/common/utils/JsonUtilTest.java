package com.crypto.common.utils;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import java.lang.reflect.InvocationTargetException;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("JsonUtil — JSON工具类")
@SuppressWarnings("deprecation") // This test intentionally verifies the legacy getObjectMapper() copy contract.
class JsonUtilTest {

    @Test
    @DisplayName("getObjectMapper返回副本，修改不影响内部实例")
    void getObjectMapper_returnsCopy_mutationSafe() {
        ObjectMapper copy1 = JsonUtil.getObjectMapper();
        ObjectMapper copy2 = JsonUtil.getObjectMapper();

        // 应该是不同实例
        assertNotSame(copy1, copy2);

        // 修改copy1不应影响后续的fromJson功能
        copy1.configure(
                com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                true
        );

        // 内部mapper仍应忽略未知属性（不受copy1修改影响）
        String json = "{\"name\":\"test\",\"unknownField\":123}";
        SimpleDto dto = JsonUtil.fromJson(json, SimpleDto.class);
        assertNotNull(dto);
        assertEquals("test", dto.getName());
    }

    @Test
    @DisplayName("toJson + fromJson 往返一致")
    void roundTrip() {
        SimpleDto original = new SimpleDto();
        original.setName("crypto");
        original.setValue(42);

        String json = JsonUtil.toJson(original);
        assertNotNull(json);

        SimpleDto restored = JsonUtil.fromJson(json, SimpleDto.class);
        assertNotNull(restored);
        assertEquals("crypto", restored.getName());
        assertEquals(42, restored.getValue());
    }

    @Test
    @DisplayName("toJson: null → null")
    void toJson_null() {
        assertNull(JsonUtil.toJson(null));
    }

    @Test
    @DisplayName("fromJson: null → null")
    void fromJson_null() {
        assertNull(JsonUtil.fromJson(null, SimpleDto.class));
    }

    @Test
    @DisplayName("fromJson: 空串 → null")
    void fromJson_empty() {
        assertNull(JsonUtil.fromJson("", SimpleDto.class));
    }

    @Test
    @DisplayName("fromJsonToMap: 正常解析")
    void fromJsonToMap_normal() {
        String json = "{\"key\":\"value\",\"num\":1}";
        Map<String, Object> map = JsonUtil.fromJsonToMap(json);
        assertNotNull(map);
        assertEquals("value", map.get("key"));
        assertEquals(1, map.get("num"));
    }

    @Test
    @DisplayName("工具类不可实例化")
    void utilityClassNotInstantiable() throws Exception {
        var ctor = JsonUtil.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        var ex = assertThrows(InvocationTargetException.class, ctor::newInstance);
        assertInstanceOf(UnsupportedOperationException.class, ex.getCause());
    }

    // 测试用的简单DTO
    static class SimpleDto {
        private String name;
        private int value;
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public int getValue() { return value; }
        public void setValue(int value) { this.value = value; }
    }
}
