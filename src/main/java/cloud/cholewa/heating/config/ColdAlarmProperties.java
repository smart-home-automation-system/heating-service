package cloud.cholewa.heating.config;

import cloud.cholewa.home.model.RoomName;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.boot.convert.DurationUnit;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Set;

/**
 * A room opening left open while it is cold outside (HAS-547, owner 2026-11-28: the notification of the garage gates,
 * below 15 C). Every duration decides when the household is told, so each carries its unit - a bare number is minutes -
 * and its bounds, pinned by a test.
 *
 * @param rooms        the rooms whose opening sensors (windows and doors) are watched, by constant name (sanctum)
 * @param openFor      how long an opening stands open before the alarm (PT15M)
 * @param below        the temperature outside, in degrees C, below which an open opening is the alarm (15)
 * @param repeatEvery  the repeat of the alarm while it holds (PT30M)
 * @param maxReminders the repeats of one alarm at most - the bound of the reminder of the payload (10)
 */
@Validated
@ConfigurationProperties(prefix = "heating.window.cold-alarm")
public record ColdAlarmProperties(
    @NotNull @DefaultValue Set<RoomName> rooms,
    @NotNull @DurationMin(minutes = 1) @DurationMax(hours = 6) @DurationUnit(ChronoUnit.MINUTES)
    Duration openFor,
    @NotNull @DecimalMin("-30") @DecimalMax("30")
    Double below,
    @NotNull @DurationMin(minutes = 5) @DurationMax(hours = 24) @DurationUnit(ChronoUnit.MINUTES)
    Duration repeatEvery,
    @NotNull @Min(0) @Max(10)
    Integer maxReminders
) {
}
