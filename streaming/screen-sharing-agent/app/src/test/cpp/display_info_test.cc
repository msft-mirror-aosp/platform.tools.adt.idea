/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

#include "accessors/display_info.h"

#include <cstdint>
#include <map>
#include <vector>

#include <gtest/gtest.h>

namespace screensharing {
namespace {

using namespace std;

DisplayInfo MakeDisplay(
    int32_t width, int32_t height, int32_t state = DisplayInfo::STATE_ON, int32_t flags = 0,
    int32_t type = DisplayInfo::TYPE_INTERNAL) {
  return DisplayInfo(width, height, /*logical_density_dpi=*/420, /*rotation=*/0, /*layer_stack=*/0, flags, type, state);
}

TEST(DisplayInfoTest, IsMirrorableDisplayPrimary) {
  EXPECT_TRUE(IsMirrorableDisplay(PRIMARY_DISPLAY_ID, MakeDisplay(1080, 2400, DisplayInfo::STATE_ON)));
  EXPECT_TRUE(IsMirrorableDisplay(PRIMARY_DISPLAY_ID, MakeDisplay(1080, 2400, DisplayInfo::STATE_OFF)));
  EXPECT_TRUE(IsMirrorableDisplay(PRIMARY_DISPLAY_ID, MakeDisplay(1080, 2400, DisplayInfo::STATE_DOZE)));
  EXPECT_TRUE(IsMirrorableDisplay(PRIMARY_DISPLAY_ID, MakeDisplay(1080, 2400, DisplayInfo::STATE_OFF, DisplayInfo::FLAG_PRIVATE)));

  EXPECT_FALSE(IsMirrorableDisplay(PRIMARY_DISPLAY_ID, DisplayInfo()));
  EXPECT_FALSE(IsMirrorableDisplay(PRIMARY_DISPLAY_ID, MakeDisplay(0, 2400)));
  EXPECT_FALSE(IsMirrorableDisplay(PRIMARY_DISPLAY_ID, MakeDisplay(1080, 0)));
}

TEST(DisplayInfoTest, IsMirrorableDisplaySecondary) {
  constexpr int32_t kSecondaryId = 2;
  EXPECT_TRUE(IsMirrorableDisplay(kSecondaryId, MakeDisplay(720, 1280, DisplayInfo::STATE_ON)));
  EXPECT_TRUE(IsMirrorableDisplay(kSecondaryId, MakeDisplay(720, 1280, DisplayInfo::STATE_VR)));
  EXPECT_TRUE(IsMirrorableDisplay(kSecondaryId, MakeDisplay(720, 1280, DisplayInfo::STATE_ON, DisplayInfo::FLAG_ROUND)));

  EXPECT_FALSE(IsMirrorableDisplay(kSecondaryId, MakeDisplay(720, 1280, DisplayInfo::STATE_OFF)));
  EXPECT_FALSE(IsMirrorableDisplay(kSecondaryId, MakeDisplay(720, 1280, DisplayInfo::STATE_DOZE)));
  EXPECT_FALSE(IsMirrorableDisplay(kSecondaryId, MakeDisplay(720, 1280, DisplayInfo::STATE_DOZE_SUSPEND)));
  EXPECT_FALSE(IsMirrorableDisplay(kSecondaryId, MakeDisplay(720, 1280, DisplayInfo::STATE_ON_SUSPEND)));
  EXPECT_FALSE(IsMirrorableDisplay(kSecondaryId, MakeDisplay(720, 1280, DisplayInfo::STATE_UNKNOWN)));
  EXPECT_FALSE(IsMirrorableDisplay(kSecondaryId, MakeDisplay(720, 1280, DisplayInfo::STATE_ON, DisplayInfo::FLAG_PRIVATE)));
  EXPECT_FALSE(IsMirrorableDisplay(kSecondaryId, DisplayInfo()));
}

TEST(DisplayInfoTest, CollectDisplaysIncludesPrimaryOffAndFiltersSecondaries) {
  DisplayInfo primary_off = MakeDisplay(1080, 2400, DisplayInfo::STATE_OFF);
  DisplayInfo secondary_on = MakeDisplay(720, 1280, DisplayInfo::STATE_ON);
  DisplayInfo secondary_off = MakeDisplay(720, 1280, DisplayInfo::STATE_OFF);
  DisplayInfo secondary_private = MakeDisplay(720, 1280, DisplayInfo::STATE_ON, DisplayInfo::FLAG_PRIVATE);
  map<int32_t, DisplayInfo> reported = {
      {PRIMARY_DISPLAY_ID, primary_off},
      {1, secondary_on},
      {2, secondary_off},
      {3, secondary_private},
      {4, DisplayInfo()},
  };
  map<int32_t, int> query_counts;

  map<int32_t, DisplayInfo> result = CollectDisplays({0, 1, 2, 3, 4}, /*current_displays=*/{}, [&](int32_t id) {
    query_counts[id]++;
    return reported.at(id);
  });

  EXPECT_EQ(result, (map<int32_t, DisplayInfo>{{PRIMARY_DISPLAY_ID, primary_off}, {1, secondary_on}}));
  EXPECT_EQ(query_counts[PRIMARY_DISPLAY_ID], 1);
}

TEST(DisplayInfoTest, CollectDisplaysQueriesPrimarySeparatelyWhenOmitted) {
  DisplayInfo primary_off = MakeDisplay(1080, 2400, DisplayInfo::STATE_OFF);
  DisplayInfo secondary_on = MakeDisplay(720, 1280, DisplayInfo::STATE_ON);
  map<int32_t, int> query_counts;

  map<int32_t, DisplayInfo> result = CollectDisplays({2}, /*current_displays=*/{}, [&](int32_t id) {
    query_counts[id]++;
    return id == PRIMARY_DISPLAY_ID ? primary_off : secondary_on;
  });

  EXPECT_EQ(result, (map<int32_t, DisplayInfo>{{PRIMARY_DISPLAY_ID, primary_off}, {2, secondary_on}}));
  EXPECT_EQ(query_counts[PRIMARY_DISPLAY_ID], 1);
  EXPECT_EQ(query_counts[2], 1);
}

TEST(DisplayInfoTest, CollectDisplaysDoesNotRequeryPrimaryWhenPresentAndInvalid) {
  DisplayInfo cached_primary = MakeDisplay(1080, 2400, DisplayInfo::STATE_ON);
  map<int32_t, int> query_counts;

  map<int32_t, DisplayInfo> result = CollectDisplays(
      {PRIMARY_DISPLAY_ID}, {{PRIMARY_DISPLAY_ID, cached_primary}}, [&](int32_t id) {
        query_counts[id]++;
        return DisplayInfo();
      });

  EXPECT_EQ(result, (map<int32_t, DisplayInfo>{{PRIMARY_DISPLAY_ID, cached_primary}}));
  EXPECT_EQ(query_counts[PRIMARY_DISPLAY_ID], 1);
}

TEST(DisplayInfoTest, CollectDisplaysFallsBackToCachedPrimaryWhenOmittedAndInvalid) {
  DisplayInfo cached_primary = MakeDisplay(1080, 2400, DisplayInfo::STATE_ON);
  DisplayInfo secondary_on = MakeDisplay(720, 1280, DisplayInfo::STATE_ON);
  map<int32_t, int> query_counts;

  map<int32_t, DisplayInfo> result = CollectDisplays(
      {2}, {{PRIMARY_DISPLAY_ID, cached_primary}}, [&](int32_t id) {
        query_counts[id]++;
        return id == PRIMARY_DISPLAY_ID ? DisplayInfo() : secondary_on;
      });

  EXPECT_EQ(result, (map<int32_t, DisplayInfo>{{PRIMARY_DISPLAY_ID, cached_primary}, {2, secondary_on}}));
  EXPECT_EQ(query_counts[PRIMARY_DISPLAY_ID], 1);
}

TEST(DisplayInfoTest, CollectDisplaysOmitsPrimaryWhenInvalidAndUncached) {
  DisplayInfo secondary_on = MakeDisplay(720, 1280, DisplayInfo::STATE_ON);

  map<int32_t, DisplayInfo> present_result = CollectDisplays(
      {PRIMARY_DISPLAY_ID, 2}, /*current_displays=*/{}, [&](int32_t id) {
        return id == PRIMARY_DISPLAY_ID ? DisplayInfo() : secondary_on;
      });
  EXPECT_EQ(present_result, (map<int32_t, DisplayInfo>{{2, secondary_on}}));

  map<int32_t, DisplayInfo> omitted_result = CollectDisplays(
      {2}, /*current_displays=*/{}, [&](int32_t id) {
        return id == PRIMARY_DISPLAY_ID ? DisplayInfo() : secondary_on;
      });
  EXPECT_EQ(omitted_result, (map<int32_t, DisplayInfo>{{2, secondary_on}}));
}

TEST(DisplayInfoTest, CollectDisplaysHandlesEmptyDisplayIds) {
  DisplayInfo cached_primary = MakeDisplay(1080, 2400, DisplayInfo::STATE_ON);
  DisplayInfo fresh_primary = MakeDisplay(1080, 2400, DisplayInfo::STATE_OFF);

  map<int32_t, DisplayInfo> fresh_result = CollectDisplays(
      {}, {{PRIMARY_DISPLAY_ID, cached_primary}}, [&](int32_t) { return fresh_primary; });
  EXPECT_EQ(fresh_result, (map<int32_t, DisplayInfo>{{PRIMARY_DISPLAY_ID, fresh_primary}}));

  map<int32_t, DisplayInfo> cached_result = CollectDisplays(
      {}, {{PRIMARY_DISPLAY_ID, cached_primary}}, [&](int32_t) { return DisplayInfo(); });
  EXPECT_EQ(cached_result, (map<int32_t, DisplayInfo>{{PRIMARY_DISPLAY_ID, cached_primary}}));
}

}  // namespace
}  // namespace screensharing
