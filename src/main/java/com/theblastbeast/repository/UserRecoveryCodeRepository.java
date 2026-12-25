package com.theblastbeast.repository;

import com.theblastbeast.domain.entity.UserRecoveryCode;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRecoveryCodeRepository extends JpaRepository<UserRecoveryCode, Long> {

    Optional<UserRecoveryCode> findByUserIdAndCodeHashAndUsedAtIsNull(Long userId, String codeHash);

    long countByUserIdAndUsedAtIsNull(Long userId);

    @Modifying
    @Query("delete from UserRecoveryCode c where c.user.id = :userId")
    int deleteAllByUserId(@Param("userId") Long userId);
}
