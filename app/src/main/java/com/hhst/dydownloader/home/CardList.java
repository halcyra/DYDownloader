package com.hhst.dydownloader.home;

import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.ResourceItem;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class CardList {
  private CardList() {}

  public static List<Card> build(
      List<ResourceItem> resources, Collection<Card> queueCards,
      String query, CardType filter, Comparator<ResourceItem> comparator) {
    String normalizedQuery = query.toLowerCase(Locale.ROOT);
    Set<String> queuedKeys = new HashSet<>();
    for (Card card : queueCards) queuedKeys.add(card.key());
    List<Card> display = new ArrayList<>();
    queueCards.stream()
        .filter(card -> matches(card.item(), normalizedQuery, filter))
        .sorted(Comparator.comparingLong(Card::queuedAt).reversed().thenComparing(Card::key))
        .forEach(display::add);
    resources.stream()
        .filter(item -> !queuedKeys.contains(item.key()))
        .filter(item -> matches(item, normalizedQuery, filter))
        .sorted(comparator)
        .map(Card::done)
        .forEach(display::add);
    return display;
  }

  private static boolean matches(ResourceItem item, String query, CardType filter) {
    return (filter == null || item.type() == filter)
        && (query.isEmpty()
            || item.text().toLowerCase(Locale.ROOT).contains(query)
            || item.authorNickname().toLowerCase(Locale.ROOT).contains(query));
  }
}
