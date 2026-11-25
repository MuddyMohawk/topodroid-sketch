/* @file PlotSave.java
 *
 * @author marco corvi
 * @date jan 2015
 *
 * @brief TopoDroid drawing: saving modes
 * --------------------------------------------------------
 *  Copyright This software is distributed under GPL-3.0 or later
 *  See the file COPYING.
 * --------------------------------------------------------
 */
package com.topodroid.TDX;

class PlotSave
{
  final static int SAVE     = 1; // flush and run the configured automatic export
  final static int EXPORT   = 3; // explicit export
  final static int TOGGLE   = 4; 
  final static int MODIFIED = 5; 
  final static int OVERVIEW = 6; // used by OverviewWindow to save whole therion, svg, etc.

}
