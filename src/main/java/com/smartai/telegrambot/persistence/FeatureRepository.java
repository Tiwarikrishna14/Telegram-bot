package com.smartai.telegrambot.persistence;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface FeatureRepository extends Repository<Feature, Long> {
    Feature save(Feature entity);

    Optional<Feature> findById(Long id);

    Optional<Feature> findByFeatureCode(String featureCode);

    List<Feature> findByStatus(Status status);

    @Modifying
    @Query(
            value =
                    """
        insert into features (feature_code,display_name,description,status)
        values (:code,:name,:description,'ACTIVE')
        on conflict (feature_code) do update
        set display_name=excluded.display_name, description=excluded.description
        where (features.display_name,features.description)
            is distinct from (excluded.display_name,excluded.description)
        """,
            nativeQuery = true)
    void synchronize(String code, String name, String description);
}
