package com.example.busbooking.business.port.repository;

import com.example.busbooking.domain.model.Location;
import com.example.busbooking.domain.model.PageRequestSpec;
import com.example.busbooking.domain.model.PageResult;
import java.util.List;
import java.util.Optional;

public interface LocationRepository {
    List<Location> search(String query);

    default PageResult<Location> searchPage(String query, PageRequestSpec page) {
        return PageResult.slice(search(query), page);
    }
    Optional<Location> findById(Long id);
    boolean existsByIdentity(String name, String province, String address, Long excludedId);
    Location save(Location location);
}
