package com.topodroid.store;

import java.util.*;

/** Retention is computed in publication order. Neither the wall clock nor a restored
 * database's revision can tell us which generation was published last. */
public final class BackupRetention {
  private BackupRetention() { }

  public static final int MIN_COMPLETE = 3;
  public static final int DEFAULT_NEWEST = 10;
  public static final int DEFAULT_DAYS = 30;

  public static final class Rule {
    public final String id;
    public final int newest, days;
    public final boolean pin;
    public Rule(String id) { this(id,DEFAULT_NEWEST,DEFAULT_DAYS,false); }
    public Rule(String id,int newest,int days,boolean pin) {
      if (id==null || id.trim().isEmpty() || newest<0 || days<0)
        throw new IllegalArgumentException("Invalid retention rule");
      this.id=id;
      this.newest=newest;
      this.days=days;
      this.pin=pin;
    }
  }

  static final class Item {
    final String id;
    final long day;
    final List<Rule> rules;
    final boolean fullVerified, protectedCopy;
    Item(String id,long day,List<Rule> rules,boolean fullVerified,boolean protectedCopy) {
      this.id=id;
      this.day=day;
      this.rules=rules;
      this.fullVerified=fullVerified;
      this.protectedCopy=protectedCopy;
    }
  }

  static long localDay(long millis) {
    return (millis+TimeZone.getDefault().getOffset(millis))/86400000L;
  }

  /** Input contains only complete versions, oldest first. Apply the latest stored
   * policy independently to each trigger, including ones no longer scheduled. */
  static Set<String> eligible(List<Item> items,long today) {
    Set<String> expired = new LinkedHashSet<>();
    Map<String,Rule> rules = new HashMap<>();
    Map<String,Integer> counts = new HashMap<>();
    Map<String,Set<Long>> days = new HashMap<>();
    boolean haveFull = false;
    for (int i=items.size()-1;i>=0;--i) {
      Item item = items.get(i);
      boolean keep = item.protectedCopy || items.size()-i<=MIN_COMPLETE || item.rules.isEmpty();
      if (item.fullVerified && !haveFull) {
        haveFull=true;
        keep=true;
      }
      for (Rule membership : item.rules) {
        if (!rules.containsKey(membership.id)) {
          rules.put(membership.id,membership);
          counts.put(membership.id,0);
          days.put(membership.id,new HashSet<>());
        }
        Rule rule=rules.get(membership.id);
        int n=counts.get(rule.id)+1;
        counts.put(rule.id,n);
        if (n<=rule.newest) keep=true;
        // A clock reversal cannot expire versions from a future day.
        if (item.day>today || (item.day>today-rule.days && days.get(rule.id).add(item.day))) keep=true;
      }
      if (!keep) expired.add(item.id);
    }
    return expired;
  }
}
