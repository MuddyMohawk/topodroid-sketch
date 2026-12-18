package com.topodroid.store;

import com.topodroid.qa.TestFeatures;
import java.util.*;
import org.junit.Test;
import static com.topodroid.store.BackupRetention.*;
import static org.junit.Assert.*;

@TestFeatures(TestFeatures.Feature.DATA)
public class BackupRetentionTest {
  private static Item item(int n,int day,boolean full,boolean protect,Rule... rules) {
    return new Item("v"+n,day,Arrays.asList(rules),full,protect);
  }

  @Test public void defaultKeepsTenRecentAndThirtyCivilDays() {
    Rule interval=new Rule("interval");
    List<Item> history=new ArrayList<>();
    for (int n=1;n<=32;++n) history.add(item(n,n,true,false,interval));
    for (int n=33;n<=43;++n) history.add(item(n,32,true,false,interval));
    assertEquals(new HashSet<>(Arrays.asList("v1","v2","v32","v33")),eligible(history,32));
  }

  @Test public void triggersOverlapAndAStoppedTriggerKeepsItsOwnWindow() {
    Rule interval=new Rule("interval",1,1,false);
    Rule close=new Rule("close",2,0,false);
    Rule manual=new Rule("manual",1,0,false);
    List<Item> history=Arrays.asList(item(1,10,true,false,manual),item(2,11,true,false,close),
        item(3,11,true,false,interval),item(4,12,true,false,interval,close),
        item(5,12,true,false,close),item(6,12,true,false,interval),
        item(7,12,true,false,interval),item(8,12,true,false,interval));
    assertEquals(new HashSet<>(Arrays.asList("v2","v3")),eligible(history,12));
  }

  @Test public void tinyPolicyRespectsReadersPinsLastVerifiedFullAndClockReversal() {
    Rule tiny=new Rule("auto",0,0,false);
    List<Item> history=Arrays.asList(item(1,1,true,false,tiny),item(2,2,false,true,tiny),
        item(3,3,false,true,tiny),item(4,4,false,false,tiny),item(5,17,false,false,tiny),
        item(6,8,false,false,tiny),item(7,8,false,false,tiny),item(8,8,false,false,tiny));
    assertEquals(Collections.singleton("v4"),eligible(history,8));
    assertTrue(eligible(history.subList(0,3),8).isEmpty());
  }
}
