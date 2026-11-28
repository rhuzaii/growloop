package com.growloop.business.service;

import com.growloop.business.persistence.BusinessRepository;
import java.text.Normalizer;
import java.util.Locale;
import org.springframework.stereotype.Component;

/** Join slugs: lowercase letters/digits/hyphens, 3–60 characters, unique among live businesses. */
@Component
public class SlugGenerator {

    public static final String PATTERN = "^[a-z0-9](?:[a-z0-9-]{1,58}[a-z0-9])$";
    private final BusinessRepository businesses;

    public SlugGenerator(BusinessRepository businesses) {
        this.businesses = businesses;
    }

    public String uniqueSlugFor(String name) {
        String base = Normalizer.normalize(name, Normalizer.Form.NFKD).replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-+|-+$)", "");
        if (base.length() > 52) {
            base = base.substring(0, 52).replaceAll("-+$", "");
        }
        if (base.length() < 3) {
            base = (base + "-cafe").replaceAll("^-+", "");
        }
        String candidate = base;
        for (int i = 2; businesses.findLiveBySlug(candidate).isPresent(); i++) {
            candidate = base + "-" + i;
        }
        return candidate;
    }
}
