/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.audit.core.geo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.geo.IpScope;
import org.junit.jupiter.api.Test;

/** The geo dataset parser and the lookup table it builds: range syntax, CIDR rows, scope order, failures. */
class IpGeoCsvTest {

    private static final String SAMPLE = """
            # sample dataset
            start_ip,end_ip,country,province,city
            1.0.1.0,1.0.3.255,中国,福建省,福州市
            1.0.4.0/22,澳大利亚,维多利亚州,墨尔本
            192.0.2.10,192.0.2.10,中国,北京市,
            """;

    @Test
    void parsesRangesAndCidrRowsAndSkipsCommentsAndHeader() {
        IpGeoCsv.Dataset dataset = IpGeoCsv.parse(SAMPLE);
        assertEquals(3, dataset.rows());
        IpGeoTable table = dataset.table();

        assertEquals(new IpGeoView(IpScope.PUBLIC, "中国 福建省 福州市"), table.resolve("1.0.2.7"));
        assertEquals(new IpGeoView(IpScope.PUBLIC, "澳大利亚 维多利亚州 墨尔本"), table.resolve("1.0.7.255"));
        assertEquals(new IpGeoView(IpScope.PUBLIC, "中国 北京市"), table.resolve("192.0.2.10"));
    }

    @Test
    void classifiesLocalAndPrivateAddressesBeforeConsultingTheDataset() {
        IpGeoTable table = IpGeoCsv.parse(SAMPLE).table();

        assertEquals(new IpGeoView(IpScope.LOCAL, null), table.resolve("127.0.0.1"));
        assertEquals(new IpGeoView(IpScope.LOCAL, null), table.resolve("::1"));
        assertEquals(new IpGeoView(IpScope.PRIVATE, null), table.resolve("10.1.2.3"));
        assertEquals(new IpGeoView(IpScope.PRIVATE, null), table.resolve("172.16.0.5"));
        assertEquals(new IpGeoView(IpScope.PRIVATE, null), table.resolve("192.168.1.10"));
        assertEquals(new IpGeoView(IpScope.PRIVATE, null), table.resolve("100.64.0.1"));
        assertEquals(new IpGeoView(IpScope.PRIVATE, null), table.resolve("169.254.169.254"));
        assertEquals(new IpGeoView(IpScope.PRIVATE, null), table.resolve("fe80::1"));
        assertEquals(new IpGeoView(IpScope.PRIVATE, null), table.resolve("fd12:3456::1"));
    }

    @Test
    void publicAddressOutsideEveryRangeOrUnparseableValueIsUnknownNotAnError() {
        IpGeoTable table = IpGeoCsv.parse(SAMPLE).table();

        assertEquals(new IpGeoView(IpScope.PUBLIC, null), table.resolve("8.8.8.8"));
        assertEquals(IpScope.NONE, table.resolve("not-an-ip").scope());
        assertEquals(IpScope.NONE, table.resolve("").scope());
        assertEquals(IpScope.NONE, table.resolve(null).scope());
        assertEquals(IpScope.PUBLIC, table.resolve("2001:4860:4860::8888").scope());
        assertNull(table.resolve("2001:4860:4860::8888").location());
    }

    @Test
    void rejectsMalformedRowsWithTheLineNumber() {
        IllegalArgumentException reversed = assertThrows(
                IllegalArgumentException.class,
                () -> IpGeoCsv.parse("start,end,country,province,city\n10.0.0.9,10.0.0.1,中国,福建省,福州市"));
        assertEquals(true, reversed.getMessage().contains("line 2"));

        IllegalArgumentException notIp = assertThrows(
                IllegalArgumentException.class,
                () -> IpGeoCsv.parse("start,end,country,province,city\n1.0.0.1.2,1.0.0.9,中国,福建省,福州市"));
        assertEquals(true, notIp.getMessage().contains("line 2"));

        IllegalArgumentException overlapping = assertThrows(
                IllegalArgumentException.class,
                () -> IpGeoCsv.parse("start,end,country,province,city\n1.0.0.0,1.0.0.255,中国,福建省,福州市\n"
                        + "1.0.0.128,1.0.1.255,中国,福建省,福州市"));
        assertEquals(true, overlapping.getMessage().contains("line 3"));
    }

    @Test
    void rejectsEmptyDatasetsAndMissingPlaces() {
        assertThrows(IllegalArgumentException.class, () -> IpGeoCsv.parse(""));
        assertThrows(IllegalArgumentException.class, () -> IpGeoCsv.parse("# only a comment\n"));
        assertThrows(IllegalArgumentException.class, () -> IpGeoCsv.parse("1.0.0.1,1.0.0.9,,,"));
    }
}
