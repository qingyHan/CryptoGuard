package com.crypto.api.config;

import com.baomidou.mybatisplus.annotation.TableField;
import com.crypto.api.entity.PaperTradingPosition;
import com.crypto.api.entity.PaperTradingTrade;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MysqlInitSchemaContractTest {

    @Test
    void paperTradingTradeShouldEscapeMysqlSignalKeywordInDdlAndEntityMapping() throws Exception {
        String sql = Files.readString(Path.of("..", "docker", "mysql", "init", "init.sql").normalize());
        Matcher matcher = Pattern.compile(
                        "(?s)CREATE TABLE IF NOT EXISTS paper_trading_trade \\((.*?)\\) ENGINE")
                .matcher(sql);

        assertTrue(matcher.find(), "paper_trading_trade DDL must exist");
        String ddlBody = matcher.group(1);
        assertTrue(ddlBody.contains("`signal` VARCHAR(128)"), "MySQL keyword column must be quoted");
        assertFalse(Pattern.compile("(?m)^\\s+signal\\s+VARCHAR").matcher(ddlBody).find(),
                "bare signal column breaks MySQL initialization");

        Field signalField = PaperTradingTrade.class.getDeclaredField("signal");
        TableField tableField = signalField.getAnnotation(TableField.class);
        assertTrue(tableField != null && "`signal`".equals(tableField.value()),
                "MyBatis Plus mapping must quote the signal column too");
    }

    @Test
    void paperTradingPositionShouldEscapeMysqlIntervalKeywordInDdlAndEntityMapping() throws Exception {
        String sql = Files.readString(Path.of("..", "docker", "mysql", "init", "init.sql").normalize());
        Matcher matcher = Pattern.compile(
                        "(?s)CREATE TABLE IF NOT EXISTS paper_trading_position \\((.*?)\\) ENGINE")
                .matcher(sql);

        assertTrue(matcher.find(), "paper_trading_position DDL must exist");
        String ddlBody = matcher.group(1);
        assertTrue(ddlBody.contains("`interval` VARCHAR(16)"), "MySQL keyword column must be quoted");
        assertFalse(Pattern.compile("(?m)^\\s+interval\\s+VARCHAR").matcher(ddlBody).find(),
                "bare interval column is ambiguous in MySQL initialization");

        Field intervalField = PaperTradingPosition.class.getDeclaredField("interval");
        TableField tableField = intervalField.getAnnotation(TableField.class);
        assertTrue(tableField != null && "`interval`".equals(tableField.value()),
                "MyBatis Plus mapping must quote the interval column too");
    }
}
